package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PortMirrorContainer;
import com.marrow.hostcore.WorldEventGate;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Server-thread JVM sidecar for Marrow's offline catch-up, fast-forward, forecast, and
 * in-memory factory timeline rewind (strictly server-safe with no client-package imports and
 * zero reflection).
 *
 * <p>Pairs each native {@code SnapshotStore} entry (keyed by {@code snapshot_id}, up to 32 slots)
 * with:
 * <ol>
 *   <li>Deep {@link ItemStack#copy()} snapshots of online {@link ServerPlayer} inventories
 *       (main, armor, offhand, and mapped equipment slots), carried cursor stack,
 *       {@link PlayerEnderChestContainer}, selected hotbar slot, and XP.</li>
 *   <li>A bounded {@value #MAX_BLOCK_DELTAS}-entry {@code MarrowBlock} delta log replayed in
 *       reverse with {@link #REWIND_BLOCK_FLAGS} so {@code affectNeighborsAfterRemoval} and
 *       {@code onPlace} do not re-emit {@code EV_BLOCK_*} events or drop items.</li>
 *   <li>Bounded, shared copy-on-write (CoW) snapshots of vanilla block-entity {@link Container}s:
 *       eagerly captured at snapshot time for all currently {@code portSync}-published containers
 *       and any container open in an online player's {@code containerMenu} (reusing identical
 *       prior-snapshot copies), plus lazily captured before mutation on
 *       {@code CMD_STORAGE_TRANSFER} and player {@code useItemOn}. Unopened
 *       {@link RandomizableContainer} loot chests and {@link WorldlyContainerHolder} blocks (such
 *       as composters, whose {@code setChanged()} mutates block state) are excluded. Newly loaded
 *       untracked containers mutated solely by vanilla hoppers, furnaces, or droppers after a
 *       snapshot are not retroactively captured from post-mutation {@code setChanged()} tail
 *       hooks.</li>
 * </ol>
 *
 * <p>All mutating timeline actions are gated strictly to non-dedicated, non-published
 * singleplayer sessions so multiplayer and dedicated-server inventories are never altered.
 */
public final class Mc264TimelineSidecar {

    /** Maximum retained sidecar snapshots (matches native {@code TIMELINE_MAX_SNAPSHOTS}). */
    public static final int MAX_SNAPSHOTS = 32;

    /** Maximum retained {@code MarrowBlock} state-change records in the delta ring. */
    public static final int MAX_BLOCK_DELTAS = 16_384;

    /** Maximum indexed live {@code MarrowBlock} positions tracked while snapshots exist. */
    public static final int MAX_KNOWN_MARROW_BLOCKS = 65_536;

    /** Maximum distinct CoW vanilla containers attached to a single snapshot. */
    public static final int MAX_COW_CONTAINERS_PER_SNAPSHOT = 1_024;

    /** Maximum total unique {@link ItemStack} slots retained across all CoW container snapshots. */
    public static final int MAX_COW_TOTAL_SLOTS = 65_536;

    /** Maximum loaded dropped {@link ItemEntity}s captured in a single snapshot before fail-closed overflow. */
    public static final int MAX_SNAPSHOT_ITEM_ENTITIES = 4_096;

    /** Maximum {@code marrow.ctl.sim.flush_step} calls executed within a single server tick. */
    public static final int MAX_FLUSH_ITERS_PER_TICK = 64;

    /** Maximum queued {@code QUERY_TIMELINE_ACTION} ({@code 28}) records claimed per server tick. */
    public static final int MAX_ACTIONS_PER_TICK = 8;

    /** Default per-server-tick wall-clock slice budget for fast-forward / catch-up (ms). */
    public static final int DEFAULT_SLICE_MS = 25;

    /** Default total wall-clock budget for fast-forward / catch-up (ms). */
    public static final long DEFAULT_FF_MAX_MS = 5_000L;

    /** Default synchronous wall-clock budget for dry-run forecast (ms). */
    public static final long DEFAULT_FORECAST_MAX_MS = 500L;

    /** Hard maximum simulated ticks per run (8 hours at 20 TPS). */
    public static final long MAX_TICKS = 576_000L;

    /** Hard maximum wall-clock budget (ms) accepted by native {@code timeline.blood}. */
    public static final long MAX_BUDGET_MS = 600_000L;

    /** Reserved built-in {@code MarrowScreen} ID for the Catch-Up and Timeline UI. */
    public static final int SCREEN_TIMELINE = 0xFF02;

    /** Native {@code flush_step} return code when a destination SPSC ring is full (yield). */
    public static final int SIM_FLUSH_ERR_RING_FULL = -5;

    /** Native {@code flush_step} return code when no destination ring is attached. */
    public static final int SIM_FLUSH_ERR_NO_RING = -6;

    /** Native return code when a mod trapped or was quarantined during simulation/restore. */
    public static final int SIM_ERR_MOD_TRAP = -7;

    /** Native return code when a snapshot or flush record exceeds its hard byte limit. */
    public static final int SIM_ERR_TOO_LARGE = -8;

    /**
     * Block-update flags used during rewind replay: notifies clients ({@code UPDATE_CLIENTS})
     * while omitting {@code UPDATE_NEIGHBORS} and setting {@code UPDATE_SKIP_ALL_SIDEEFFECTS}
     * so {@code LevelChunk.setBlockState} skips {@code affectNeighborsAfterRemoval},
     * {@code onPlace}, drops, and block-entity side effects.
     */
    public static final int REWIND_BLOCK_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

    /** Host-only control key for Unix epoch ms on world load and save. */
    public static final String CTL_WORLD_TIME_MS = "marrow.ctl.sim.world_time_ms";

    /** Host-only control key for capturing an in-memory snapshot. */
    public static final String CTL_SNAPSHOT = "marrow.ctl.sim.snapshot";

    /** Host-only control key for restoring an in-memory snapshot. */
    public static final String CTL_RESTORE = "marrow.ctl.sim.restore";

    /** Host-only control key for synchronous dry-run forecast. */
    public static final String CTL_RUN_FORECAST = "marrow.ctl.sim.run_forecast";

    /** Host-only control key for starting a time-sliced fast-forward or catch-up job. */
    public static final String CTL_START_FF = "marrow.ctl.sim.start_ff";

    /** Host-only control key for advancing one slice of an active fast-forward job. */
    public static final String CTL_STEP_FF = "marrow.ctl.sim.step_ff";

    /** Host-only control key for cancelling an active fast-forward job. */
    public static final String CTL_CANCEL_FF = "marrow.ctl.sim.cancel_ff";

    /** Host-only control key for draining one bounded batch of coalesced commands. */
    public static final String CTL_FLUSH_STEP = "marrow.ctl.sim.flush_step";

    /** Host-only control key for dismissing a pending offline catch-up offer. */
    public static final String CTL_SKIP_CATCHUP = "marrow.ctl.sim.skip_catchup";

    /** Host-only control key for opening or closing a built-in runtime screen. */
    public static final String CTL_OPEN_BUILTIN = "marrow.ctl.ui.open_builtin";

    /** Public runtime config key and JVM system property for offline catch-up mode. */
    public static final String CFG_CATCHUP_MODE = "marrow.catchup.mode";

    /** Extra server ticks to poll {@code Q28} after {@code 0xFF02} closes (catches {@code Skip}). */
    private static final int POST_CLOSE_POLL_TICKS = 4;

    /** Maximum pre-mutation block-state hints kept within a single server tick. */
    private static final int MAX_PRE_STATE_HINTS = 64;

    /** Maximum snapshot label bytes accepted in {@code Q28} / {@code CTL_SNAPSHOT}. */
    private static final int MAX_LABEL_BYTES = 256;

    /** Palette predicate matching any Marrow-registered block state. */
    private static final Predicate<BlockState> MARROW_BLOCK_STATE =
        st -> st != null && st.getBlock() instanceof MarrowBlockBases.MarrowBlockRef;

    /** Minimal native control/query bridge so state-machine tests run without a live DLL. */
    public interface NativeOps {
        /** Sends a {@code marrow.ctl.*} control command and returns the native status code. */
        int setControl(String key, String value);

        /** Sends a public config key (used only for {@code -Dmarrow.catchup.mode}). */
        int setConfig(String key, String value);

        /** Executes a two-step {@code marrow_query} and returns the bytes, or {@code null}. */
        byte[] queryBytes(long kind, long arg);

        /** Drains the native {@code server_cmd} SPSC ring on the server thread. */
        void drainServerCommands();

        /** Emits a structured warning diagnostic. */
        void warn(String code, String message);
    }

    /** Adapter callbacks for world lookup, mirror reconciliation, and chunk scanning. */
    public interface WorldHooks {
        /** Resolves a loaded {@link ServerLevel} for a Marrow dimension ID, or {@code null}. */
        ServerLevel levelForDim(int dim);

        /** Scans currently loaded server chunks for existing {@code MarrowBlockRef} states. */
        void scanLoadedChunks(ChunkScanner scanner);

        /**
         * Eagerly captures all currently {@code portSync}-published vanilla block-entity containers
         * and any container currently open in an online player's {@code containerMenu} (including
         * both halves of a double chest) into snapshot {@code snapshotId}.
         */
        void capturePublishedAndOpenContainers(MinecraftServer server, long snapshotId);

        /** Clears cached inventory hash and immediately republishes {@code player_inv} mirror. */
        void republishPlayerInventory(ServerPlayer player);

        /** Reconciles {@code portSync} mirror faces for a restored vanilla container. */
        void reconcileContainerPort(int dim, BlockPos pos, ServerLevel level);

        /** Drains any queued {@code portSync} updates after container restoration. */
        void drainDirtyContainerPorts(MinecraftServer server);

        /** Clears emitted redstone when a {@code MarrowBlock} is replaced during rewind. */
        void clearEmittedRedstone(int dim, int x, int y, int z);

        /**
         * Closes any currently open mod {@code MarrowScreen} (ID {@code < 0xFF00}) on the client
         * thread after a rewind, leaving built-in screens such as {@code 0xFF02} open.
         */
        default void closeOpenModScreen() {}
    }

    /** Callback receiving each currently loaded server chunk during initial snapshot seeding. */
    @FunctionalInterface
    public interface ChunkScanner {
        /** Visits one loaded server chunk in {@code dim}. */
        void accept(int dim, LevelChunk chunk);
    }

    /** Parsed {@code QUERY_TIMELINE_ACTION} ({@code 28}) request. */
    public record TimelineAction(
        String op,
        long id,
        long ticks,
        long maxMs,
        String label,
        boolean exact
    ) {}

    /** Outcome of a {@link #rewindToSnapshot} attempt. */
    public enum RewindStatus {
        /** Native state and JVM sidecar restored cleanly. */
        OK,
        /** Rejected because the session is dedicated or published (not local singleplayer). */
        DENIED_NOT_SINGLEPLAYER,
        /** Rejected because a fast-forward job is still running or flushing. */
        BUSY,
        /** Rejected because the requested snapshot ID is not present in the sidecar. */
        NOT_FOUND,
        /** Rejected (fail-closed) because the 16,384-entry block delta log overflowed. */
        BLOCK_DELTA_OVERFLOW,
        /** Rejected (fail-closed) because the vanilla-container CoW budget overflowed. */
        CONTAINER_COW_OVERFLOW,
        /** Rejected (fail-closed) because loaded dropped item entities exceeded the snapshot cap. */
        ITEM_ENTITY_OVERFLOW,
        /** Native {@code marrow.ctl.sim.restore} returned an error code. */
        NATIVE_ERROR
    }

    /** Summary returned by {@link #rewindToSnapshot}. */
    public record RewindResult(
        RewindStatus status,
        long snapshotId,
        int nativeRc,
        int playersRestored,
        int blocksRestored,
        int blocksSkippedUnloaded,
        int containersRestored,
        int containersSkippedUnloaded
    ) {
        static RewindResult fail(RewindStatus status, long id, int rc) {
            return new RewindResult(status, id, rc, 0, 0, 0, 0, 0);
        }
    }

    /** Outcome of {@link #onWorldLoad}. */
    public enum WorldLoadOutcome {
        /** Ignored (dedicated, published, uninitialized, or no pending catch-up). */
        NONE,
        /** Queued deferred open of {@code 0xFF02} Catch-Up prompt screen. */
        PROMPT_OPENED,
        /** Started an automatic offline catch-up job ({@code marrow.catchup.mode=auto}). */
        AUTO_STARTED
    }

    /** One recorded {@code MarrowBlock} transition in the bounded delta ring. */
    static final class BlockDelta {
        final long seq;
        final int dim;
        final long pos64;
        final BlockState oldState;
        final BlockState newState;

        BlockDelta(long seq, int dim, long pos64, BlockState oldState, BlockState newState) {
            this.seq = seq;
            this.dim = dim;
            this.pos64 = pos64;
            this.oldState = oldState;
            this.newState = newState;
        }
    }

    /** Immutable deep-copied player inventory, carried stack, ender chest, and XP snapshot. */
    static final class PlayerSnapshot {
        final UUID uuid;
        final ItemStack[] invSlots;
        final int selectedSlot;
        final ItemStack carried;
        final ItemStack[] enderSlots;
        final int experienceLevel;
        final float experienceProgress;
        final int totalExperience;

        PlayerSnapshot(
            UUID uuid,
            ItemStack[] invSlots,
            int selectedSlot,
            ItemStack carried,
            ItemStack[] enderSlots,
            int experienceLevel,
            float experienceProgress,
            int totalExperience
        ) {
            this.uuid = uuid;
            this.invSlots = invSlots;
            this.selectedSlot = selectedSlot;
            this.carried = carried;
            this.enderSlots = enderSlots;
            this.experienceLevel = experienceLevel;
            this.experienceProgress = experienceProgress;
            this.totalExperience = totalExperience;
        }
    }

    /** Reference-counted immutable CoW snapshot of a single vanilla {@link Container}. */
    static final class ContainerSnapshot {
        final ItemStack[] slots;
        int refCount;

        ContainerSnapshot(ItemStack[] slots) {
            this.slots = slots;
        }
    }

    /** Immutable snapshot of one loaded, alive, non-empty dropped {@link ItemEntity}. */
    static final class ItemEntitySnap {
        final ResourceKey<Level> dimension;
        final int dim;
        final double x;
        final double y;
        final double z;
        final double vx;
        final double vy;
        final double vz;
        final ItemStack item;
        final int age;
        final int pickupDelay;
        final UUID uuid;
        final CompoundTag nbt;

        ItemEntitySnap(
            ResourceKey<Level> dimension,
            int dim,
            double x,
            double y,
            double z,
            double vx,
            double vy,
            double vz,
            ItemStack item,
            int age,
            int pickupDelay,
            UUID uuid,
            CompoundTag nbt
        ) {
            this.dimension = dimension;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.item = item;
            this.age = age;
            this.pickupDelay = pickupDelay;
            this.uuid = uuid;
            this.nbt = nbt;
        }
    }

    /** Result of a bounded {@link ItemEntity} scan across all loaded server levels. */
    record ItemEntityCapture(List<ItemEntitySnap> items, boolean overflow) {}

    /** Minimal world sink for deterministic {@link ItemEntity} replay and unit tests. */
    interface ItemEntityWorld {
        /** Discards all currently alive loaded {@link ItemEntity}s across loaded levels. */
        void discardAllLoaded();

        /** Returns {@code true} when the chunk containing {@code snap} is currently loaded. */
        boolean isChunkLoaded(ItemEntitySnap snap);

        /** Spawns a fresh {@link ItemEntity} copy from {@code snap}. */
        void spawnCopy(ItemEntitySnap snap);
    }

    /** Sidecar entry bound to one native {@code snapshot_id}. */
    static final class SidecarSnapshot {
        final long id;
        final long blockSeq;
        final Map<UUID, PlayerSnapshot> players;
        final Map<PortMirrorContainer.SyncTracker.BlockKey, ContainerSnapshot> containers = new HashMap<>();
        final List<ItemEntitySnap> itemEntities;
        boolean blockDeltaOverflow;
        boolean containerCowOverflow;
        boolean itemEntityOverflow;

        SidecarSnapshot(long id, long blockSeq, Map<UUID, PlayerSnapshot> players) {
            this(id, blockSeq, players, List.of(), false);
        }

        SidecarSnapshot(
            long id,
            long blockSeq,
            Map<UUID, PlayerSnapshot> players,
            List<ItemEntitySnap> itemEntities,
            boolean itemEntityOverflow
        ) {
            this.id = id;
            this.blockSeq = blockSeq;
            this.players = players;
            this.itemEntities = itemEntities != null ? itemEntities : List.of();
            this.itemEntityOverflow = itemEntityOverflow;
        }
    }

    /** Parsed subset of {@code QUERY_TIMELINE_JSON} ({@code 27}). */
    record TimelineStatus(
        Set<Long> snapshotIds,
        String pendingMode,
        long pendingTicks,
        boolean pendingPackHashChanged,
        boolean hasActiveJob,
        long pendingFlushCmds
    ) {}

    private final LinkedHashMap<Long, SidecarSnapshot> snapshots = new LinkedHashMap<>();
    private final ArrayDeque<BlockDelta> deltaLog = new ArrayDeque<>();
    private final HashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> knownMarrowBlocks = new HashMap<>();
    private final LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> preStateHints = new LinkedHashMap<>();

    private volatile boolean hasSnapshots;
    private volatile boolean replaying;
    private boolean knownBlocksOverflow;
    private long nextBlockSeq;
    private int totalCowSlots;

    private boolean jobActive;
    private boolean flushPending;
    private int postClosePollTicks;
    private long lastPackEpoch = Long.MIN_VALUE;
    private boolean catchupModePropApplied;
    private boolean pendingWorldLoadNotify;
    private int sliceMs = DEFAULT_SLICE_MS;

    /** Returns {@code true} only for a local, non-dedicated, non-published singleplayer server. */
    public static boolean isSingleplayerAllowed(MinecraftServer srv) {
        return srv != null && !srv.isDedicatedServer() && !srv.isPublished();
    }

    /** Formats a 64-bit pack hash as a 16-character lowercase hexadecimal string. */
    public static String formatPackHash(long packHash) {
        return String.format(Locale.ROOT, "%016x", packHash);
    }

    /**
     * Returns {@code true} when at least one sidecar snapshot is retained.
     * Safe for lock-free zero-tax gating inside hot {@link Mc264Adapter} hooks.
     */
    public boolean hasSnapshots() {
        return hasSnapshots;
    }

    /** Returns {@code true} while a rewind is actively replaying blocks or containers. */
    public boolean isReplaying() {
        return replaying;
    }

    /** Returns {@code true} while a time-sliced fast-forward or catch-up job is running. */
    public boolean isJobActive() {
        return jobActive;
    }

    /** Returns {@code true} while coalesced {@code SimCmdSink} commands still need flushing. */
    public boolean isFlushPending() {
        return flushPending;
    }

    /** Returns the number of retained sidecar snapshots. */
    public int snapshotCount() {
        return snapshots.size();
    }

    /** Returns the number of retained {@code MarrowBlock} delta-log entries. */
    public int blockDeltaCount() {
        return deltaLog.size();
    }

    /** Returns the total unique {@link ItemStack} slots currently held by CoW container copies. */
    public int totalCowSlots() {
        return totalCowSlots;
    }

    /** Returns {@code true} if {@code snapshotId} exists and its block delta log overflowed. */
    public boolean isBlockDeltaOverflow(long snapshotId) {
        SidecarSnapshot s = snapshots.get(Long.valueOf(snapshotId));
        return s != null && s.blockDeltaOverflow;
    }

    /** Returns {@code true} if {@code snapshotId} exists and its container CoW budget overflowed. */
    public boolean isContainerCowOverflow(long snapshotId) {
        SidecarSnapshot s = snapshots.get(Long.valueOf(snapshotId));
        return s != null && s.containerCowOverflow;
    }

    /** Returns {@code true} if {@code snapshotId} exists and its loaded item-entity cap overflowed. */
    public boolean isItemEntityOverflow(long snapshotId) {
        SidecarSnapshot s = snapshots.get(Long.valueOf(snapshotId));
        return s != null && s.itemEntityOverflow;
    }

    /** Returns the configured per-tick slice budget in milliseconds. */
    public int sliceMs() {
        return sliceMs;
    }

    /** Sets the per-tick slice budget in milliseconds (clamped to {@code 1..600000}). */
    public void setSliceMs(int ms) {
        this.sliceMs = Math.max(1, (int) Math.min(MAX_BUDGET_MS, ms));
    }

    /**
     * Clears retained snapshots, block deltas, indexed {@code MarrowBlock}s, and CoW container
     * copies without discarding {@link #flushPending} (used when a world is published to LAN so a
     * cancelled fast-forward job can still finish draining).
     */
    void clearSnapshotsAndTracking() {
        snapshots.clear();
        hasSnapshots = false;
        deltaLog.clear();
        knownMarrowBlocks.clear();
        preStateHints.clear();
        knownBlocksOverflow = false;
        nextBlockSeq = 0L;
        totalCowSlots = 0;
    }

    /** Clears all retained snapshots, block deltas, CoW container copies, and active-job flags. */
    public void clear() {
        clearSnapshotsAndTracking();
        jobActive = false;
        flushPending = false;
        postClosePollTicks = 0;
        pendingWorldLoadNotify = false;
        replaying = false;
    }

    /**
     * Clears sidecar state and resets {@code -Dmarrow.catchup.mode} forwarding when
     * {@code packEpoch} changes across a hot pack swap (since native {@code rt_timeline_reset()}
     * drops {@code SLOT_TIMELINE} and its explicit catch-up mode).
     */
    public boolean syncPackEpoch(long packEpoch) {
        if (lastPackEpoch == Long.MIN_VALUE) {
            lastPackEpoch = packEpoch;
            return false;
        }
        if (lastPackEpoch != packEpoch) {
            lastPackEpoch = packEpoch;
            catchupModePropApplied = false;
            clear();
            return true;
        }
        return false;
    }

    /** Creates the live {@link NativeOps} adapter wrapping {@link HostCoreRuntime}. */
    static NativeOps nativeOpsFor(HostCoreRuntime runtime) {
        return new NativeOps() {
            @Override
            public int setControl(String key, String value) {
                return runtime.setControl(key, value);
            }

            @Override
            public int setConfig(String key, String value) {
                return runtime.setConfig(key, value);
            }

            @Override
            public byte[] queryBytes(long kind, long arg) {
                return runtime.queryBytes(kind, arg);
            }

            @Override
            public void drainServerCommands() {
                runtime.drainServerCommands();
            }

            @Override
            public void warn(String code, String message) {
                runtime.diagnostics().warn(code, message);
            }
        };
    }

    private static boolean hasAnyTimelineMods(HostCoreRuntime runtime) {
        return runtime.mountedClotCount() > 0
            || (runtime.activeHooksMask() & HostAbi.HOOK_SERVER_TICK) != 0L;
    }

    // -------------------------------------------------------------------------
    // World lifecycle: load, save, stop
    // -------------------------------------------------------------------------

    /**
     * Handles {@code onServerLoadLevel}: clears stale prior-world sidecar state, forwards any
     * explicit {@code -Dmarrow.catchup.mode} property, notifies native {@code timeline.bcfg} with
     * real Unix epoch ms and {@code pack_hash}, and opens {@code 0xFF02} (or starts auto catch-up)
     * when eligible in singleplayer.
     */
    public WorldLoadOutcome onWorldLoad(MinecraftServer srv, HostCoreRuntime runtime) {
        clear();
        if (runtime == null) {
            return WorldLoadOutcome.NONE;
        }
        syncPackEpoch(runtime.packEpoch());
        if (!runtime.isInitialized()) {
            pendingWorldLoadNotify = true;
            return WorldLoadOutcome.NONE;
        }
        if (!hasAnyTimelineMods(runtime)) {
            return WorldLoadOutcome.NONE;
        }
        boolean dedicated = runtime.isDedicatedServer() || (srv != null && srv.isDedicatedServer());
        boolean published = srv != null && srv.isPublished();
        boolean headless = runtime.isHeadless();
        String packHash = formatPackHash(runtime.requiredPackHash());
        String propMode = System.getProperty(CFG_CATCHUP_MODE);
        return onWorldLoadWith(
            nativeOpsFor(runtime),
            System.currentTimeMillis(),
            dedicated,
            published,
            headless,
            packHash,
            propMode
        );
    }

    /** Testable core of {@link #onWorldLoad}. */
    WorldLoadOutcome onWorldLoadWith(
        NativeOps ops,
        long nowUnixMs,
        boolean dedicated,
        boolean published,
        boolean headless,
        String packHash,
        String catchupModeProp
    ) {
        pendingWorldLoadNotify = false;
        if (ops == null) {
            return WorldLoadOutcome.NONE;
        }
        if (!catchupModePropApplied && catchupModeProp != null) {
            String trimmed = catchupModeProp.trim().toLowerCase(Locale.ROOT);
            if ("prompt".equals(trimmed) || "auto".equals(trimmed) || "off".equals(trimmed)) {
                if (ops.setConfig(CFG_CATCHUP_MODE, trimmed) == 0) {
                    catchupModePropApplied = true;
                }
            }
        }
        String safeHash = isValidHex(packHash) ? packHash : "0000000000000000";
        long safeNow = Math.max(0L, nowUnixMs);
        String payload = "load=" + safeNow
            + ";dedicated=" + (dedicated ? "1" : "0")
            + ";headless=" + (headless ? "1" : "0")
            + ";pack_hash=" + safeHash;
        int rc = ops.setControl(CTL_WORLD_TIME_MS, payload);
        if (rc != 1 || dedicated || published) {
            return WorldLoadOutcome.NONE;
        }
        TimelineStatus status = parseTimelineStatus(ops.queryBytes(HostCoreRuntime.QUERY_TIMELINE_JSON, 0L));
        if (status == null || status.pendingTicks() <= 0L || status.pendingPackHashChanged()) {
            return WorldLoadOutcome.NONE;
        }
        if ("auto".equals(status.pendingMode())) {
            int src = startFastForwardWith(ops, status.pendingTicks(), DEFAULT_FF_MAX_MS, sliceMs, false, "catchup");
            return src == 0 ? WorldLoadOutcome.AUTO_STARTED : WorldLoadOutcome.NONE;
        }
        if ("prompt".equals(status.pendingMode())) {
            if (ops.setControl(CTL_OPEN_BUILTIN, "0xFF02") == 0) {
                return WorldLoadOutcome.PROMPT_OPENED;
            }
        }
        return WorldLoadOutcome.NONE;
    }

    /** Records the real Unix epoch ms timestamp and {@code pack_hash} on singleplayer save. */
    public void onServerSave(MinecraftServer srv, HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized() || !hasAnyTimelineMods(runtime)) {
            return;
        }
        boolean dedicated = runtime.isDedicatedServer() || (srv != null && srv.isDedicatedServer());
        if (dedicated) {
            return;
        }
        onServerSaveWith(
            nativeOpsFor(runtime),
            System.currentTimeMillis(),
            false,
            formatPackHash(runtime.requiredPackHash())
        );
    }

    /** Testable core of {@link #onServerSave}. */
    int onServerSaveWith(NativeOps ops, long nowUnixMs, boolean dedicated, String packHash) {
        if (ops == null || dedicated) {
            return 0;
        }
        String safeHash = isValidHex(packHash) ? packHash : "0000000000000000";
        long safeNow = Math.max(0L, nowUnixMs);
        String payload = "save=" + safeNow + ";dedicated=0;pack_hash=" + safeHash;
        int rc = ops.setControl(CTL_WORLD_TIME_MS, payload);
        if (rc < 0) {
            ops.warn("TIMELINE_SAVE_FAILED", "Failed to write timeline.bcfg (rc=" + rc + ")");
        }
        return rc;
    }

    /**
     * Cancels any running fast-forward job (before the final save) and drains one bounded flush
     * batch so already-simulated commands land cleanly before shutdown.
     */
    public void onBeforeServerStop(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized()) {
            return;
        }
        if (jobActive || flushPending) {
            NativeOps ops = nativeOpsFor(runtime);
            if (jobActive) {
                cancelFastForwardWith(ops);
            }
            if (flushPending) {
                pumpFlush(ops);
            }
        }
    }

    /** Clears all sidecar state on server stop / world unload. */
    public void onServerStop() {
        clear();
    }

    // -------------------------------------------------------------------------
    // Server-tick pump: Q28 poll, 25 ms step_ff slice, bounded flush_step drain
    // -------------------------------------------------------------------------

    /**
     * Returns {@code true} when {@code onServerTick} should poll {@code QUERY_TIMELINE_ACTION}
     * ({@code 28}). A bare 0-mod session with {@code 0xFF02} closed returns {@code false} and
     * performs zero {@code marrow_query} calls.
     */
    boolean shouldPollActions(boolean hasServerTickMods, boolean timelineOpen) {
        if (timelineOpen) {
            postClosePollTicks = POST_CLOSE_POLL_TICKS;
            return true;
        }
        if (postClosePollTicks > 0) {
            postClosePollTicks--;
            return true;
        }
        return hasServerTickMods || jobActive || flushPending || hasSnapshots;
    }

    /**
     * Runs one server-tick timeline pump:
     * <ol>
     *   <li>Clears stale sidecar state if {@code packEpoch} changed.</li>
     *   <li>Flushes any deferred {@code onWorldLoad} notification once initialized.</li>
     *   <li>Polls {@code QUERY_TIMELINE_ACTION} ({@code 28}) when gated active.</li>
     *   <li>Advances one {@value #DEFAULT_SLICE_MS} ms slice of an active fast-forward job.</li>
     *   <li>Runs the bounded {@code flush_step} + {@code drainServerCommands()} loop, yielding
     *       on {@code -5} ({@link #SIM_FLUSH_ERR_RING_FULL}).</li>
     * </ol>
     */
    public void onServerTick(MinecraftServer srv, HostCoreRuntime runtime, WorldHooks hooks) {
        preStateHints.clear();
        if (srv == null || runtime == null || !runtime.isInitialized()) {
            return;
        }
        syncPackEpoch(runtime.packEpoch());
        if (pendingWorldLoadNotify) {
            onWorldLoad(srv, runtime);
        }
        boolean hasServerTickMods = (runtime.activeHooksMask() & HostAbi.HOOK_SERVER_TICK) != 0L;
        boolean timelineOpen = runtime.isActiveScreenOpen() && runtime.activeScreenId() == SCREEN_TIMELINE;
        if (!shouldPollActions(hasServerTickMods, timelineOpen)) {
            return;
        }
        tickWith(srv, nativeOpsFor(runtime), hooks, isSingleplayerAllowed(srv), System.currentTimeMillis());
    }

    /** Testable server-tick pump core. */
    void tickWith(MinecraftServer srv, NativeOps ops, WorldHooks hooks, boolean allowed, long nowUnixMs) {
        // If a singleplayer world was just published to LAN, cancel any running job and drop
        // snapshots/tracking while keeping flushPending so the cancelled job finishes draining.
        if (!allowed) {
            if (jobActive) {
                cancelFastForwardWith(ops);
            }
            if (hasSnapshots) {
                clearSnapshotsAndTracking();
            }
        }

        for (int i = 0; i < MAX_ACTIONS_PER_TICK; i++) {
            byte[] raw = ops.queryBytes(HostCoreRuntime.QUERY_TIMELINE_ACTION, 0L);
            if (raw == null || raw.length == 0) {
                break;
            }
            TimelineAction action = parseActionJson(raw);
            if (action == null) {
                ops.warn("TIMELINE_BAD_ACTION", "Ignored malformed QUERY_TIMELINE_ACTION payload");
                continue;
            }
            if (!allowed) {
                ops.warn("TIMELINE_DENIED", "Ignored timeline action '" + action.op() + "' outside local singleplayer");
                continue;
            }
            executeAction(srv, ops, hooks, action, nowUnixMs);
        }

        if (jobActive && allowed) {
            pumpSlice(ops);
        }
        if (flushPending) {
            int pushed = pumpFlush(ops);
            if (pushed > 0 && hooks != null && srv != null) {
                hooks.drainDirtyContainerPorts(srv);
            }
        }
    }

    /** Executes one parsed {@code Q28} action (caller must have verified singleplayer gate). */
    private void executeAction(
        MinecraftServer srv,
        NativeOps ops,
        WorldHooks hooks,
        TimelineAction action,
        long nowUnixMs
    ) {
        switch (action.op()) {
            case "snapshot" -> {
                long id = takeSnapshotWith(srv, ops, hooks, action.label(), nowUnixMs, true);
                if (id < 1L) {
                    notifyPlayers(srv, "Marrow snapshot failed (rc=" + id + ").");
                }
            }
            case "rewind" -> {
                RewindResult res = rewindToSnapshotWith(srv, ops, hooks, action.id(), true);
                if (res.status() != RewindStatus.OK) {
                    notifyPlayers(srv, formatRewindFailure(res));
                } else if (res.blocksSkippedUnloaded() > 0 || res.containersSkippedUnloaded() > 0) {
                    notifyPlayers(
                        srv,
                        "Rewound to snapshot #" + res.snapshotId()
                            + " (skipped " + res.blocksSkippedUnloaded() + " unloaded block(s), "
                            + res.containersSkippedUnloaded() + " unloaded container(s))."
                    );
                }
            }
            case "catchup_start" -> {
                long ticks = action.ticks() > 0L ? action.ticks() : resolvePendingTicks(ops);
                long maxMs = action.maxMs() > 0L ? action.maxMs() : DEFAULT_FF_MAX_MS;
                int rc = startFastForwardWith(ops, ticks, maxMs, sliceMs, action.exact(), "catchup");
                if (rc < 0) {
                    ops.warn("TIMELINE_FF_START_FAILED", "catchup_start failed (rc=" + rc + ")");
                }
            }
            case "ff" -> {
                long maxMs = action.maxMs() > 0L ? action.maxMs() : DEFAULT_FF_MAX_MS;
                int rc = startFastForwardWith(ops, action.ticks(), maxMs, sliceMs, action.exact(), "ff");
                if (rc < 0) {
                    ops.warn("TIMELINE_FF_START_FAILED", "ff start failed (rc=" + rc + ")");
                }
            }
            case "catchup_preview", "forecast" -> {
                long ticks = action.ticks() > 0L ? action.ticks() : resolvePendingTicks(ops);
                long maxMs = action.maxMs() > 0L ? action.maxMs() : DEFAULT_FORECAST_MAX_MS;
                int rc = runForecastWith(ops, ticks, maxMs, action.exact());
                if (rc < 0) {
                    ops.warn("TIMELINE_FORECAST_FAILED", action.op() + " failed (rc=" + rc + ")");
                }
            }
            case "catchup_skip" -> skipCatchupWith(ops, nowUnixMs);
            case "cancel" -> cancelFastForwardWith(ops);
            default -> ops.warn("TIMELINE_UNKNOWN_ACTION", "Unknown timeline action op='" + action.op() + "'");
        }
    }

    private static long resolvePendingTicks(NativeOps ops) {
        TimelineStatus st = parseTimelineStatus(ops.queryBytes(HostCoreRuntime.QUERY_TIMELINE_JSON, 0L));
        return st != null ? st.pendingTicks() : 0L;
    }

    /** Starts a time-sliced fast-forward or catch-up job (singleplayer-gated). */
    public int startFastForward(
        MinecraftServer srv,
        HostCoreRuntime runtime,
        long ticks,
        long maxMs,
        boolean exact,
        String reason
    ) {
        if (!isSingleplayerAllowed(srv) || runtime == null || !runtime.isInitialized()) {
            return -3;
        }
        return startFastForwardWith(nativeOpsFor(runtime), ticks, maxMs, sliceMs, exact, reason);
    }

    int startFastForwardWith(NativeOps ops, long ticks, long maxMs, int stepSliceMs, boolean exact, String reason) {
        if (ops == null || ticks <= 0L) {
            return -2;
        }
        if (jobActive || flushPending) {
            return -1;
        }
        long clampedTicks = Math.min(MAX_TICKS, ticks);
        long clampedMax = clampBudget(maxMs, DEFAULT_FF_MAX_MS);
        long clampedSlice = clampBudget(stepSliceMs, DEFAULT_SLICE_MS);
        String safeReason = "catchup".equals(reason) ? "catchup" : "ff";
        String json = "{\"ticks\":" + clampedTicks
            + ",\"max_ms\":" + clampedMax
            + ",\"slice_ms\":" + clampedSlice
            + ",\"exact\":" + exact
            + ",\"reason\":\"" + safeReason + "\"}";
        int rc = ops.setControl(CTL_START_FF, json);
        if (rc == 0) {
            jobActive = true;
        }
        return rc;
    }

    /** Runs a synchronous non-mutating forecast (singleplayer-gated). */
    public int runForecast(MinecraftServer srv, HostCoreRuntime runtime, long ticks, long maxMs, boolean exact) {
        if (!isSingleplayerAllowed(srv) || runtime == null || !runtime.isInitialized()) {
            return -3;
        }
        return runForecastWith(nativeOpsFor(runtime), ticks, maxMs, exact);
    }

    int runForecastWith(NativeOps ops, long ticks, long maxMs, boolean exact) {
        if (ops == null || ticks <= 0L) {
            return -2;
        }
        if (jobActive || flushPending) {
            return -1;
        }
        long clampedTicks = Math.min(MAX_TICKS, ticks);
        long clampedMax = clampBudget(maxMs, DEFAULT_FORECAST_MAX_MS);
        String json = "{\"ticks\":" + clampedTicks
            + ",\"max_ms\":" + clampedMax
            + ",\"exact\":" + exact + "}";
        return ops.setControl(CTL_RUN_FORECAST, json);
    }

    /** Cancels an active fast-forward job and marks already-coalesced commands for flushing. */
    public int cancelFastForward(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized()) {
            return -2;
        }
        return cancelFastForwardWith(nativeOpsFor(runtime));
    }

    int cancelFastForwardWith(NativeOps ops) {
        if (ops == null) {
            return -2;
        }
        int rc = ops.setControl(CTL_CANCEL_FF, "");
        if (jobActive) {
            jobActive = false;
            flushPending = true;
        }
        return rc;
    }

    /** Dismisses a pending offline catch-up offer and updates {@code timeline.bcfg}. */
    int skipCatchupWith(NativeOps ops, long nowUnixMs) {
        if (ops == null) {
            return -2;
        }
        return ops.setControl(CTL_SKIP_CATCHUP, Long.toString(Math.max(0L, nowUnixMs)));
    }

    /** Marks a job started externally (for example via a server command) so this sidecar pumps it. */
    public void notifyExternalJobStarted() {
        this.jobActive = true;
    }

    /** Marks coalesced commands pending flush (for example after an external cancel). */
    public void notifyFlushPending() {
        this.flushPending = true;
    }

    /** Advances one slice of the active fast-forward job. */
    int pumpSlice(NativeOps ops) {
        if (!jobActive || ops == null) {
            return 0;
        }
        int rc = ops.setControl(CTL_STEP_FF, Integer.toString(sliceMs));
        if (rc == 1) {
            return 1;
        }
        jobActive = false;
        if (rc == 0 || rc == SIM_ERR_MOD_TRAP) {
            flushPending = true;
            if (rc == SIM_ERR_MOD_TRAP) {
                ops.warn("TIMELINE_MOD_TRAP", "Fast-forward aborted because a mod trapped or was quarantined");
            }
        } else if (rc != -2) {
            flushPending = true;
            ops.warn("TIMELINE_STEP_FAILED", "marrow.ctl.sim.step_ff returned rc=" + rc);
        }
        return rc;
    }

    /**
     * Drains coalesced {@code SimCmdSink} commands in bounded batches ({@code <= 64} iterations
     * per tick). Calls {@link NativeOps#drainServerCommands()} after each {@code > 0} batch,
     * retries once after draining on {@code -5} ({@link #SIM_FLUSH_ERR_RING_FULL}), and then
     * yields to the next tick so a full {@code client_cmd} ring (for example
     * {@code CMD_MARK_SECTION_DIRTY} / {@code CMD_DIRTY_CHUNK}) can never spin forever.
     */
    int pumpFlush(NativeOps ops) {
        if (!flushPending || ops == null) {
            return 0;
        }
        int totalPushed = 0;
        boolean retriedRingFull = false;
        for (int iter = 0; iter < MAX_FLUSH_ITERS_PER_TICK; iter++) {
            int rc = ops.setControl(CTL_FLUSH_STEP, "");
            if (rc > 0) {
                totalPushed += rc;
                retriedRingFull = false;
                ops.drainServerCommands();
                continue;
            }
            if (rc == 0) {
                flushPending = false;
                break;
            }
            if (rc == SIM_FLUSH_ERR_RING_FULL) {
                if (!retriedRingFull) {
                    retriedRingFull = true;
                    ops.drainServerCommands();
                    continue;
                }
                break;
            }
            if (rc == -1 && jobActive) {
                // Busy while a tracked job is still active: yield to the next tick.
                break;
            }
            // Non-retryable error (e.g. -1 with no active job, SIM_FLUSH_ERR_NO_RING = -6,
            // SIM_ERR_TOO_LARGE = -8, -2). Clear flushPending so HOOK_SERVER_TICK never stalls.
            flushPending = false;
            ops.warn("TIMELINE_FLUSH_FAILED", "marrow.ctl.sim.flush_step aborted with non-retryable rc=" + rc);
            break;
        }
        return totalPushed;
    }

    // -------------------------------------------------------------------------
    // Snapshot capture, eviction, and rewind
    // -------------------------------------------------------------------------

    /**
     * Captures a paired native + JVM sidecar snapshot (singleplayer-gated).
     * Returns the assigned {@code snapshot_id >= 1}, or a negative error code.
     */
    public long takeSnapshot(MinecraftServer srv, HostCoreRuntime runtime, WorldHooks hooks, String label) {
        return takeSnapshot(srv, runtime, hooks, label, System.currentTimeMillis());
    }

    /**
     * Captures a paired native + JVM sidecar snapshot (singleplayer-gated) with an explicit
     * wall-clock timestamp in Unix milliseconds.
     * Returns the assigned {@code snapshot_id >= 1}, or a negative error code.
     */
    public long takeSnapshot(
        MinecraftServer srv,
        HostCoreRuntime runtime,
        WorldHooks hooks,
        String label,
        long nowUnixMs
    ) {
        if (!isSingleplayerAllowed(srv) || runtime == null || !runtime.isInitialized()) {
            return -3L;
        }
        syncPackEpoch(runtime.packEpoch());
        return takeSnapshotWith(srv, nativeOpsFor(runtime), hooks, label, nowUnixMs, true);
    }

    long takeSnapshotWith(
        MinecraftServer srv,
        NativeOps ops,
        WorldHooks hooks,
        String label,
        long nowUnixMs,
        boolean allowed
    ) {
        if (ops == null || !allowed) {
            return -3L;
        }
        if (jobActive || flushPending) {
            return -1L;
        }
        String cleanLabel = sanitizeLabel(label);
        StringBuilder sb = new StringBuilder(48 + cleanLabel.length());
        sb.append("{\"label\":");
        HostCoreRuntime.appendJsonString(sb, cleanLabel);
        sb.append(",\"unix_ms\":").append(Math.max(0L, nowUnixMs)).append('}');
        int rc = ops.setControl(CTL_SNAPSHOT, sb.toString());
        if (rc < 1) {
            ops.warn("TIMELINE_SNAPSHOT_FAILED", "marrow.ctl.sim.snapshot failed (rc=" + rc + ")");
            return rc;
        }
        long snapId = Integer.toUnsignedLong(rc);
        if (snapshots.isEmpty()) {
            knownMarrowBlocks.clear();
            knownBlocksOverflow = false;
            deltaLog.clear();
            nextBlockSeq = 0L;
            if (hooks != null) {
                hooks.scanLoadedChunks(this::scanChunkMarrowBlocks);
            }
        }
        Map<UUID, PlayerSnapshot> players = new HashMap<>();
        if (srv != null && srv.getPlayerList() != null) {
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                if (sp != null) {
                    players.put(sp.getUUID(), capturePlayer(sp));
                }
            }
        }
        ItemEntityCapture itemCap = srv != null
            ? captureItemEntities(srv)
            : new ItemEntityCapture(List.of(), false);
        if (itemCap.overflow()) {
            ops.warn(
                "TIMELINE_SNAPSHOT_ITEM_OVERFLOW",
                "Snapshot #" + snapId + " exceeded " + MAX_SNAPSHOT_ITEM_ENTITIES
                    + " loaded item entities; rewind to this snapshot will be refused"
            );
        }
        registerSidecarSnapshot(snapId, players, itemCap.items(), itemCap.overflow());
        TimelineStatus st = parseTimelineStatus(ops.queryBytes(HostCoreRuntime.QUERY_TIMELINE_JSON, 0L));
        if (st != null && !st.snapshotIds().isEmpty()) {
            retainOnlySnapshots(st.snapshotIds());
        }
        if (hooks != null && snapshots.containsKey(Long.valueOf(snapId))) {
            hooks.capturePublishedAndOpenContainers(srv, snapId);
        }
        return snapId;
    }

    /** Inserts a sidecar snapshot entry (package-private for unit tests) and enforces the 32-slot cap. */
    SidecarSnapshot registerSidecarSnapshot(long snapId, Map<UUID, PlayerSnapshot> players) {
        return registerSidecarSnapshot(snapId, players, List.of(), false);
    }

    /** Inserts a sidecar snapshot entry including captured dropped {@link ItemEntity}s. */
    SidecarSnapshot registerSidecarSnapshot(
        long snapId,
        Map<UUID, PlayerSnapshot> players,
        List<ItemEntitySnap> itemEntities,
        boolean itemEntityOverflow
    ) {
        SidecarSnapshot existing = snapshots.remove(Long.valueOf(snapId));
        if (existing != null) {
            releaseSnapshotContainers(existing);
        }
        while (snapshots.size() >= MAX_SNAPSHOTS) {
            Iterator<Map.Entry<Long, SidecarSnapshot>> it = snapshots.entrySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            SidecarSnapshot oldest = it.next().getValue();
            it.remove();
            releaseSnapshotContainers(oldest);
        }
        SidecarSnapshot snap = new SidecarSnapshot(
            snapId,
            nextBlockSeq,
            players != null ? players : Map.of(),
            itemEntities,
            itemEntityOverflow
        );
        if (knownBlocksOverflow) {
            snap.blockDeltaOverflow = true;
        }
        snapshots.put(Long.valueOf(snapId), snap);
        hasSnapshots = true;
        return snap;
    }

    /** Evicts any sidecar snapshot whose ID is no longer present in the native snapshot ring. */
    void retainOnlySnapshots(Set<Long> liveIds) {
        Iterator<Map.Entry<Long, SidecarSnapshot>> it = snapshots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, SidecarSnapshot> e = it.next();
            if (!liveIds.contains(e.getKey())) {
                releaseSnapshotContainers(e.getValue());
                it.remove();
            }
        }
        if (snapshots.isEmpty()) {
            hasSnapshots = false;
            deltaLog.clear();
            knownMarrowBlocks.clear();
            preStateHints.clear();
            knownBlocksOverflow = false;
            nextBlockSeq = 0L;
        } else {
            pruneDeltasBeforeOldestSnapshot();
        }
    }

    private void releaseSnapshotContainers(SidecarSnapshot snap) {
        for (ContainerSnapshot cs : snap.containers.values()) {
            cs.refCount--;
            if (cs.refCount <= 0) {
                totalCowSlots = Math.max(0, totalCowSlots - cs.slots.length);
            }
        }
        snap.containers.clear();
    }

    private void pruneDeltasBeforeOldestSnapshot() {
        long minSeq = Long.MAX_VALUE;
        for (SidecarSnapshot s : snapshots.values()) {
            if (!s.blockDeltaOverflow && s.blockSeq < minSeq) {
                minSeq = s.blockSeq;
            }
        }
        if (minSeq == Long.MAX_VALUE) {
            deltaLog.clear();
            return;
        }
        while (!deltaLog.isEmpty() && deltaLog.peekFirst().seq < minSeq) {
            deltaLog.removeFirst();
        }
    }

    /**
     * Rewinds native mod state plus JVM sidecar state (players, {@code MarrowBlock}s, and CoW
     * vanilla containers) to {@code requestedId} ({@code 0} = latest). Fails closed if the
     * session is not local singleplayer, if the snapshot is missing, or if either the block delta
     * log or container CoW budget overflowed.
     */
    public RewindResult rewindToSnapshot(
        MinecraftServer srv,
        HostCoreRuntime runtime,
        WorldHooks hooks,
        long requestedId
    ) {
        if (!isSingleplayerAllowed(srv) || runtime == null || !runtime.isInitialized()) {
            return RewindResult.fail(RewindStatus.DENIED_NOT_SINGLEPLAYER, requestedId, -3);
        }
        syncPackEpoch(runtime.packEpoch());
        return rewindToSnapshotWith(srv, nativeOpsFor(runtime), hooks, requestedId, true);
    }

    RewindResult rewindToSnapshotWith(
        MinecraftServer srv,
        NativeOps ops,
        WorldHooks hooks,
        long requestedId,
        boolean allowed
    ) {
        return rewindToSnapshotWith(srv, ops, hooks, requestedId, allowed,
            srv != null ? serverItemEntityWorld(srv) : null);
    }

    RewindResult rewindToSnapshotWith(
        MinecraftServer srv,
        NativeOps ops,
        WorldHooks hooks,
        long requestedId,
        boolean allowed,
        ItemEntityWorld itemWorld
    ) {
        if (!allowed || ops == null) {
            return RewindResult.fail(RewindStatus.DENIED_NOT_SINGLEPLAYER, requestedId, -3);
        }
        if (jobActive || flushPending) {
            return RewindResult.fail(RewindStatus.BUSY, requestedId, -1);
        }
        SidecarSnapshot snap = resolveSnapshot(requestedId);
        if (snap == null) {
            ops.warn("TIMELINE_REWIND_MISSING", "No sidecar snapshot for id=" + requestedId);
            return RewindResult.fail(RewindStatus.NOT_FOUND, requestedId, -2);
        }
        if (snap.blockDeltaOverflow) {
            ops.warn(
                "TIMELINE_REWIND_BLOCK_OVERFLOW",
                "Refusing rewind to snapshot #" + snap.id + ": MarrowBlock delta log exceeded " + MAX_BLOCK_DELTAS
            );
            return RewindResult.fail(RewindStatus.BLOCK_DELTA_OVERFLOW, snap.id, SIM_ERR_TOO_LARGE);
        }
        if (snap.containerCowOverflow) {
            ops.warn(
                "TIMELINE_REWIND_COW_OVERFLOW",
                "Refusing rewind to snapshot #" + snap.id + ": vanilla container CoW budget exceeded"
            );
            return RewindResult.fail(RewindStatus.CONTAINER_COW_OVERFLOW, snap.id, SIM_ERR_TOO_LARGE);
        }
        if (snap.itemEntityOverflow) {
            ops.warn(
                "TIMELINE_REWIND_ITEM_OVERFLOW",
                "Refusing rewind to snapshot #" + snap.id + ": loaded item entities exceeded "
                    + MAX_SNAPSHOT_ITEM_ENTITIES
            );
            return RewindResult.fail(RewindStatus.ITEM_ENTITY_OVERFLOW, snap.id, SIM_ERR_TOO_LARGE);
        }

        // 1. Restore native WorldSaveBlobs + world_mirror.ports + clear PortBus + HOOK_WORLD_LOAD.
        int rc = ops.setControl(CTL_RESTORE, "{\"id\":" + snap.id + "}");
        if (rc < 1) {
            ops.warn("TIMELINE_REWIND_FAILED", "marrow.ctl.sim.restore failed for #" + snap.id + " (rc=" + rc + ")");
            return RewindResult.fail(RewindStatus.NATIVE_ERROR, snap.id, rc);
        }
        ops.drainServerCommands();

        // 2. Restore online players (close open menu without dropping/refunding carried stack first).
        int playersRestored = 0;
        if (srv != null && srv.getPlayerList() != null) {
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                if (sp == null) {
                    continue;
                }
                PlayerSnapshot ps = snap.players.get(sp.getUUID());
                if (ps != null) {
                    restorePlayer(sp, ps);
                    if (hooks != null) {
                        hooks.republishPlayerInventory(sp);
                    }
                    playersRestored++;
                }
            }
        }
        if (hooks != null) {
            hooks.closeOpenModScreen();
        }

        // 3. Replay MarrowBlock deltas in reverse (deduplicated to earliest oldState per position).
        int blocksRestored = 0;
        int blocksSkipped = 0;
        int containersRestored = 0;
        int containersSkipped = 0;
        boolean hasNewerSnapshot = hasSnapshotAfter(snap.blockSeq, snap.id);
        LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> targets =
            collectBlockRewindTargets(snap.blockSeq);
        List<BlockDelta> inverseDeltas = hasNewerSnapshot ? new ArrayList<>(targets.size()) : List.of();

        // Preserve current container contents for any other snapshot before overwriting, even when
        // no MarrowBlock changed between snapshots (so blockSeq is identical).
        if (snapshots.size() > 1 && hooks != null && !snap.containers.isEmpty()) {
            preserveContainersBeforeRewind(snap, key -> {
                ServerLevel lvl = hooks.levelForDim(key.dim());
                if (lvl == null) {
                    return null;
                }
                BlockPos pos = unpackPos(key.pos64());
                if (!lvl.isLoaded(pos)) {
                    return null;
                }
                return resolveSingleContainer(lvl, pos);
            });
        }

        replaying = true;
        try {
            if (hooks != null) {
                for (Map.Entry<PortMirrorContainer.SyncTracker.BlockKey, BlockState> e : targets.entrySet()) {
                    PortMirrorContainer.SyncTracker.BlockKey key = e.getKey();
                    BlockState targetState = e.getValue();
                    ServerLevel lvl = hooks.levelForDim(key.dim());
                    if (lvl == null) {
                        blocksSkipped++;
                        continue;
                    }
                    BlockPos pos = unpackPos(key.pos64());
                    if (!lvl.isLoaded(pos)) {
                        blocksSkipped++;
                        continue;
                    }
                    BlockState curState = lvl.getBlockState(pos);
                    if (curState == targetState) {
                        continue;
                    }
                    if (curState.getBlock() instanceof MarrowBlockBases.MarrowBlockRef
                        && !(targetState.getBlock() instanceof MarrowBlockBases.MarrowBlockRef)) {
                        hooks.clearEmittedRedstone(key.dim(), pos.getX(), pos.getY(), pos.getZ());
                    }
                    lvl.setBlock(pos, targetState, REWIND_BLOCK_FLAGS, 0);
                    updateKnownMarrowBlock(key, targetState);
                    if (hasNewerSnapshot) {
                        inverseDeltas.add(new BlockDelta(0L, key.dim(), key.pos64(), curState, targetState));
                    }
                    blocksRestored++;
                }

                // 4. Restore CoW vanilla containers + setChanged() + reconcilePortMirror.
                for (Map.Entry<PortMirrorContainer.SyncTracker.BlockKey, ContainerSnapshot> e : snap.containers.entrySet()) {
                    PortMirrorContainer.SyncTracker.BlockKey key = e.getKey();
                    ContainerSnapshot cs = e.getValue();
                    ServerLevel lvl = hooks.levelForDim(key.dim());
                    if (lvl == null) {
                        containersSkipped++;
                        continue;
                    }
                    BlockPos pos = unpackPos(key.pos64());
                    if (!lvl.isLoaded(pos)) {
                        containersSkipped++;
                        continue;
                    }
                    Container container = resolveSingleContainer(lvl, pos);
                    if (container == null) {
                        containersSkipped++;
                        continue;
                    }
                    restoreContainerSlots(container, cs.slots);
                    container.setChanged();
                    hooks.reconcileContainerPort(key.dim(), pos, lvl);
                    containersRestored++;
                }
                if (containersRestored > 0 && srv != null) {
                    hooks.drainDirtyContainerPorts(srv);
                }
            }
            // 5. Replace loaded dropped ItemEntities so post-snapshot drops cannot duplicate items.
            if (itemWorld != null) {
                replayItemEntities(itemWorld, snap.itemEntities);
            }
        } finally {
            replaying = false;
            preStateHints.clear();
        }

        if (hasNewerSnapshot) {
            for (BlockDelta inv : inverseDeltas) {
                appendBlockDelta(inv.dim, inv.pos64, inv.oldState, inv.newState);
            }
        } else {
            truncateDeltasFrom(snap.blockSeq);
        }

        return new RewindResult(
            RewindStatus.OK,
            snap.id,
            rc,
            playersRestored,
            blocksRestored,
            blocksSkipped,
            containersRestored,
            containersSkipped
        );
    }

    private SidecarSnapshot resolveSnapshot(long requestedId) {
        if (snapshots.isEmpty()) {
            return null;
        }
        if (requestedId == 0L) {
            SidecarSnapshot last = null;
            for (SidecarSnapshot s : snapshots.values()) {
                last = s;
            }
            return last;
        }
        return snapshots.get(Long.valueOf(requestedId));
    }

    private boolean hasSnapshotAfter(long blockSeq, long selfId) {
        for (SidecarSnapshot s : snapshots.values()) {
            if (s.id != selfId && s.blockSeq > blockSeq) {
                return true;
            }
        }
        return false;
    }

    /**
     * Walks {@link #deltaLog} from newest to oldest for entries with {@code seq >= fromSeq},
     * returning the earliest {@code oldState} for each modified block position.
     */
    LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> collectBlockRewindTargets(long fromSeq) {
        LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> out = new LinkedHashMap<>();
        Iterator<BlockDelta> it = deltaLog.descendingIterator();
        while (it.hasNext()) {
            BlockDelta d = it.next();
            if (d.seq < fromSeq) {
                break;
            }
            out.put(new PortMirrorContainer.SyncTracker.BlockKey(d.dim, d.pos64), d.oldState);
        }
        return out;
    }

    void truncateDeltasFrom(long fromSeq) {
        while (!deltaLog.isEmpty() && deltaLog.peekLast().seq >= fromSeq) {
            deltaLog.removeLast();
        }
        nextBlockSeq = fromSeq;
    }

    static String formatRewindFailure(RewindResult res) {
        return switch (res.status()) {
            case BLOCK_DELTA_OVERFLOW ->
                "Cannot rewind to #" + res.snapshotId() + ": more than " + MAX_BLOCK_DELTAS
                    + " Marrow block changes occurred since that snapshot.";
            case CONTAINER_COW_OVERFLOW ->
                "Cannot rewind to #" + res.snapshotId() + ": tracked container snapshot memory limit was exceeded.";
            case ITEM_ENTITY_OVERFLOW ->
                "Cannot rewind to #" + res.snapshotId() + ": more than " + MAX_SNAPSHOT_ITEM_ENTITIES
                    + " dropped item entities were loaded when that snapshot was taken.";
            case NOT_FOUND ->
                "Cannot rewind to #" + res.snapshotId() + ": snapshot is no longer available.";
            case BUSY ->
                "Cannot rewind while a fast-forward or flush is still running.";
            case DENIED_NOT_SINGLEPLAYER ->
                "Timeline rewind is only available in local singleplayer.";
            case NATIVE_ERROR ->
                "Rewind to #" + res.snapshotId() + " failed (rc=" + res.nativeRc() + ").";
            case OK -> "";
        };
    }

    private static void notifyPlayers(MinecraftServer srv, String msg) {
        if (srv == null || msg == null || msg.isEmpty() || srv.getPlayerList() == null) {
            return;
        }
        Component line = Component.literal("[Marrow] " + msg);
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp != null) {
                sp.sendSystemMessage(line);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Dropped ItemEntity snapshot / restore helpers
    // -------------------------------------------------------------------------

    /**
     * Captures all alive, non-empty loaded {@link ItemEntity}s across {@code srv.getAllLevels()},
     * stopping early and marking {@code overflow = true} when more than
     * {@value #MAX_SNAPSHOT_ITEM_ENTITIES} exist.
     */
    static ItemEntityCapture captureItemEntities(MinecraftServer srv) {
        if (srv == null) {
            return new ItemEntityCapture(List.of(), false);
        }
        List<ItemEntitySnap> out = new ArrayList<>();
        for (ServerLevel level : srv.getAllLevels()) {
            if (level == null) {
                continue;
            }
            int limit = (MAX_SNAPSHOT_ITEM_ENTITIES - out.size()) + 1;
            List<ItemEntity> found = new ArrayList<>();
            level.getEntities(
                EntityTypes.ITEM,
                e -> e != null && e.isAlive() && !e.getItem().isEmpty(),
                found,
                limit
            );
            if (out.size() + found.size() > MAX_SNAPSHOT_ITEM_ENTITIES) {
                return new ItemEntityCapture(List.of(), true);
            }
            for (ItemEntity e : found) {
                out.add(captureItemEntity(level, e));
            }
        }
        return new ItemEntityCapture(List.copyOf(out), false);
    }

    /** Bounded collector for pre-built {@link ItemEntitySnap} lists (used by unit tests). */
    static ItemEntityCapture collectBoundedItemEntities(Iterable<ItemEntitySnap> items) {
        List<ItemEntitySnap> out = new ArrayList<>();
        for (ItemEntitySnap snap : items) {
            if (snap == null) {
                continue;
            }
            if (out.size() >= MAX_SNAPSHOT_ITEM_ENTITIES) {
                return new ItemEntityCapture(List.of(), true);
            }
            out.add(snap);
        }
        return new ItemEntityCapture(List.copyOf(out), false);
    }

    /**
     * Captures one {@link ItemEntity} with zero reflection, storing a deep {@link ItemStack#copy()}
     * plus {@link TagValueOutput} NBT so {@code Age}, {@code PickupDelay}, {@code Health},
     * {@code Owner}, and {@code Thrower} round-trip faithfully.
     */
    static ItemEntitySnap captureItemEntity(ServerLevel level, ItemEntity entity) {
        TagValueOutput tagOut = TagValueOutput.createWithContext(
            ProblemReporter.DISCARDING, level.registryAccess());
        entity.saveWithoutId(tagOut);
        CompoundTag tag = tagOut.buildResult();
        int pickupDelay = tag.getShortOr("PickupDelay", (short) 0);
        Vec3 vel = entity.getDeltaMovement();
        return new ItemEntitySnap(
            level.dimension(),
            Mc264WorldIdentity.dimensionId(level),
            entity.getX(),
            entity.getY(),
            entity.getZ(),
            vel.x,
            vel.y,
            vel.z,
            entity.getItem().copy(),
            entity.getAge(),
            pickupDelay,
            entity.getUUID(),
            tag
        );
    }

    /** Discards all currently alive loaded {@link ItemEntity}s and respawns saved ones in loaded chunks. */
    static int replayItemEntities(ItemEntityWorld world, List<ItemEntitySnap> saved) {
        world.discardAllLoaded();
        if (saved == null || saved.isEmpty()) {
            return 0;
        }
        int spawned = 0;
        for (ItemEntitySnap snap : saved) {
            if (snap == null || !world.isChunkLoaded(snap)) {
                continue;
            }
            world.spawnCopy(snap);
            spawned++;
        }
        return spawned;
    }

    private static ItemEntityWorld serverItemEntityWorld(MinecraftServer srv) {
        return new ItemEntityWorld() {
            @Override
            public void discardAllLoaded() {
                for (ServerLevel level : srv.getAllLevels()) {
                    if (level == null) {
                        continue;
                    }
                    List<? extends ItemEntity> live = level.getEntities(
                        EntityTypes.ITEM,
                        e -> e != null && e.isAlive()
                    );
                    for (ItemEntity e : live) {
                        e.discard();
                    }
                }
            }

            @Override
            public boolean isChunkLoaded(ItemEntitySnap snap) {
                if (snap.dimension == null) {
                    return false;
                }
                ServerLevel level = srv.getLevel(snap.dimension);
                if (level == null) {
                    return false;
                }
                int cx = (int) Math.floor(snap.x) >> 4;
                int cz = (int) Math.floor(snap.z) >> 4;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                return chunk != null && !chunk.isEmpty();
            }

            @Override
            public void spawnCopy(ItemEntitySnap snap) {
                if (snap.dimension == null || snap.item == null || snap.item.isEmpty()) {
                    return;
                }
                ServerLevel level = srv.getLevel(snap.dimension);
                if (level == null) {
                    return;
                }
                ItemEntity fresh = new ItemEntity(
                    level, snap.x, snap.y, snap.z, snap.item.copy(), snap.vx, snap.vy, snap.vz);
                UUID freshUuid = fresh.getUUID();
                if (snap.nbt != null) {
                    fresh.load(TagValueInput.create(
                        ProblemReporter.DISCARDING, level.registryAccess(), snap.nbt.copy()));
                } else {
                    fresh.setPickUpDelay(snap.pickupDelay);
                }
                if (fresh.isRemoved()) {
                    fresh = new ItemEntity(
                        level, snap.x, snap.y, snap.z, snap.item.copy(), snap.vx, snap.vy, snap.vz);
                    fresh.setPickUpDelay(snap.pickupDelay);
                } else {
                    fresh.setItem(snap.item.copy());
                    fresh.setPos(snap.x, snap.y, snap.z);
                    fresh.setDeltaMovement(snap.vx, snap.vy, snap.vz);
                    if (level.getEntityManager().isLoaded(fresh.getUUID())) {
                        fresh.setUUID(freshUuid);
                    }
                }
                level.addFreshEntity(fresh);
            }
        };
    }

    // -------------------------------------------------------------------------
    // Player inventory / ender chest / XP helpers
    // -------------------------------------------------------------------------

    static PlayerSnapshot capturePlayer(ServerPlayer sp) {
        Inventory inv = sp.getInventory();
        ItemStack[] invCopy = copyContainerSlots(inv);
        int selected = inv.getSelectedSlot();
        ItemStack carried = (sp.containerMenu != null && !sp.containerMenu.getCarried().isEmpty())
            ? sp.containerMenu.getCarried().copy()
            : ItemStack.EMPTY;
        PlayerEnderChestContainer ender = sp.getEnderChestInventory();
        ItemStack[] enderCopy = copyContainerSlots(ender);
        return new PlayerSnapshot(
            sp.getUUID(),
            invCopy,
            selected,
            carried,
            enderCopy,
            sp.experienceLevel,
            sp.experienceProgress,
            sp.totalExperience
        );
    }

    static void restorePlayer(ServerPlayer sp, PlayerSnapshot ps) {
        // Clear carried BEFORE closing so closeContainer never drops or refunds post-snapshot items.
        if (sp.containerMenu != null) {
            sp.containerMenu.setCarried(ItemStack.EMPTY);
            if (sp.containerMenu != sp.inventoryMenu) {
                if (sp.connection != null) {
                    sp.closeContainer();
                } else {
                    sp.doCloseContainer();
                }
            }
        }
        Inventory inv = sp.getInventory();
        restoreContainerSlots(inv, ps.invSlots);
        int sel = Math.max(0, Math.min(8, ps.selectedSlot));
        inv.setSelectedSlot(sel);
        inv.setChanged();

        PlayerEnderChestContainer ender = sp.getEnderChestInventory();
        restoreContainerSlots(ender, ps.enderSlots);
        ender.setChanged();

        if (sp.inventoryMenu != null) {
            sp.inventoryMenu.setCarried(ps.carried.isEmpty() ? ItemStack.EMPTY : ps.carried.copy());
        }
        sp.experienceLevel = ps.experienceLevel;
        sp.experienceProgress = ps.experienceProgress;
        sp.totalExperience = ps.totalExperience;

        if (sp.inventoryMenu != null) {
            sp.inventoryMenu.broadcastChanges();
            sp.inventoryMenu.broadcastFullState();
        }
        if (sp.connection != null) {
            sp.connection.send(new ClientboundSetExperiencePacket(
                ps.experienceProgress, ps.totalExperience, ps.experienceLevel
            ));
            sp.connection.send(new ClientboundSetHeldSlotPacket(sel));
        }
    }

    static ItemStack[] copyContainerSlots(Container container) {
        int size = container != null ? Math.max(0, container.getContainerSize()) : 0;
        ItemStack[] out = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            ItemStack st = container.getItem(i);
            out[i] = (st == null || st.isEmpty()) ? ItemStack.EMPTY : st.copy();
        }
        return out;
    }

    static void restoreContainerSlots(Container container, ItemStack[] saved) {
        int curSize = container.getContainerSize();
        int savedLen = saved != null ? saved.length : 0;
        for (int i = 0; i < curSize; i++) {
            if (i < savedLen && saved[i] != null && !saved[i].isEmpty()) {
                container.setItem(i, saved[i].copy());
            } else {
                container.setItem(i, ItemStack.EMPTY);
            }
        }
    }

    // -------------------------------------------------------------------------
    // MarrowBlock 16,384-entry delta log
    // -------------------------------------------------------------------------

    /** Scans a loaded server chunk's section palettes to index live {@code MarrowBlockRef} states. */
    public void scanChunkMarrowBlocks(int dim, LevelChunk chunk) {
        if (chunk == null || chunk.isEmpty() || knownBlocksOverflow) {
            return;
        }
        LevelChunkSection[] sections = chunk.getSections();
        if (sections == null) {
            return;
        }
        ChunkPos cp = chunk.getPos();
        int baseX = cp.x() << 4;
        int baseZ = cp.z() << 4;
        int minSecY = chunk.getMinSectionY();
        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection sec = sections[si];
            if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(MARROW_BLOCK_STATE)) {
                continue;
            }
            int baseY = (minSecY + si) << 4;
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        BlockState st = sec.getBlockState(lx, ly, lz);
                        if (st != null && st.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
                            long pos64 = WorldEventGate.packBlockPos(baseX + lx, baseY + ly, baseZ + lz);
                            seedKnownMarrowBlock(new PortMirrorContainer.SyncTracker.BlockKey(dim, pos64), st);
                            if (knownBlocksOverflow) {
                                return;
                            }
                        }
                    }
                }
            }
        }
    }

    private void seedKnownMarrowBlock(PortMirrorContainer.SyncTracker.BlockKey key, BlockState state) {
        if (knownMarrowBlocks.containsKey(key)) {
            knownMarrowBlocks.put(key, state);
            return;
        }
        if (knownMarrowBlocks.size() >= MAX_KNOWN_MARROW_BLOCKS) {
            markAllSnapshotsBlockOverflow();
            return;
        }
        knownMarrowBlocks.put(key, state);
    }

    private void updateKnownMarrowBlock(PortMirrorContainer.SyncTracker.BlockKey key, BlockState state) {
        if (state != null && state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            seedKnownMarrowBlock(key, state);
        } else {
            knownMarrowBlocks.remove(key);
        }
    }

    private void markAllSnapshotsBlockOverflow() {
        knownBlocksOverflow = true;
        for (SidecarSnapshot s : snapshots.values()) {
            s.blockDeltaOverflow = true;
        }
    }

    /**
     * Records the exact pre-mutation {@link BlockState} right before a player placement,
     * player break, or {@code CMD_SET_BLOCK} so {@link #onBlockChanged} preserves replaced
     * non-air blocks (such as water, snow, or tall grass).
     */
    public void recordPreStateHint(int dim, long pos64, BlockState oldState) {
        if (!hasSnapshots || replaying || oldState == null) {
            return;
        }
        PortMirrorContainer.SyncTracker.BlockKey key = new PortMirrorContainer.SyncTracker.BlockKey(dim, pos64);
        if (preStateHints.size() >= MAX_PRE_STATE_HINTS && !preStateHints.containsKey(key)) {
            Iterator<PortMirrorContainer.SyncTracker.BlockKey> it = preStateHints.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        preStateHints.putIfAbsent(key, oldState);
    }

    /**
     * Observes a post-write server block state change. Records a delta when either the previous
     * or new state is a {@link MarrowBlockBases.MarrowBlockRef}. Zero-tax when no snapshots exist.
     */
    public void onBlockChanged(int dim, long pos64, BlockState newState) {
        if (!hasSnapshots || replaying || newState == null) {
            return;
        }
        PortMirrorContainer.SyncTracker.BlockKey key = new PortMirrorContainer.SyncTracker.BlockKey(dim, pos64);
        BlockState known = knownMarrowBlocks.get(key);
        BlockState hint = preStateHints.remove(key);
        boolean newIsMarrow = newState.getBlock() instanceof MarrowBlockBases.MarrowBlockRef;
        BlockState prev = known != null ? known : hint;
        boolean prevIsMarrow = prev != null && prev.getBlock() instanceof MarrowBlockBases.MarrowBlockRef;
        if (!prevIsMarrow && !newIsMarrow) {
            return;
        }
        if (prev == null) {
            prev = Blocks.AIR.defaultBlockState();
        }
        if (prev == newState) {
            return;
        }
        updateKnownMarrowBlock(key, newState);
        appendBlockDelta(dim, pos64, prev, newState);
    }

    /** Appends one raw delta record (package-private for direct ring-overflow unit tests). */
    void appendBlockDelta(int dim, long pos64, BlockState oldState, BlockState newState) {
        if (!hasSnapshots) {
            return;
        }
        while (deltaLog.size() >= MAX_BLOCK_DELTAS) {
            BlockDelta evicted = deltaLog.removeFirst();
            for (SidecarSnapshot s : snapshots.values()) {
                if (s.blockSeq <= evicted.seq) {
                    s.blockDeltaOverflow = true;
                }
            }
        }
        deltaLog.addLast(new BlockDelta(nextBlockSeq++, dim, pos64, oldState, newState));
    }

    // -------------------------------------------------------------------------
    // Vanilla container copy-on-write (CoW)
    // -------------------------------------------------------------------------

    /**
     * Lazily snapshots {@code container}'s contents (via {@link ItemStack#copy()}) for every
     * active snapshot that has not yet captured {@code (dim, pos64)}. A single immutable copy is
     * shared across all snapshots taken before this first mutation.
     *
     * <p>Skips unopened {@link RandomizableContainer} loot chests so loot tables are never
     * prematurely unpacked without player luck.
     */
    public boolean captureContainerIfAbsent(int dim, long pos64, Container container) {
        if (!hasSnapshots || replaying || container == null) {
            return false;
        }
        if (container instanceof RandomizableContainer rc && rc.getLootTable() != null) {
            return false;
        }
        PortMirrorContainer.SyncTracker.BlockKey key = new PortMirrorContainer.SyncTracker.BlockKey(dim, pos64);
        boolean anyNeeds = false;
        for (SidecarSnapshot s : snapshots.values()) {
            if (!s.containerCowOverflow && !s.containers.containsKey(key)) {
                anyNeeds = true;
                break;
            }
        }
        if (!anyNeeds) {
            return false;
        }
        int size = container.getContainerSize();
        if (size <= 0) {
            return false;
        }
        if (totalCowSlots > MAX_COW_TOTAL_SLOTS - size) {
            for (SidecarSnapshot s : snapshots.values()) {
                if (!s.containers.containsKey(key)) {
                    s.containerCowOverflow = true;
                }
            }
            return false;
        }
        ItemStack[] copied = copyContainerSlots(container);
        return attachContainerCopy(key, copied);
    }

    /** Attaches a pre-copied slot array to all snapshots lacking {@code key} (also used by tests). */
    boolean attachContainerCopy(PortMirrorContainer.SyncTracker.BlockKey key, ItemStack[] copied) {
        if (!hasSnapshots || copied == null || copied.length == 0) {
            return false;
        }
        if (totalCowSlots > MAX_COW_TOTAL_SLOTS - copied.length) {
            for (SidecarSnapshot s : snapshots.values()) {
                if (!s.containers.containsKey(key)) {
                    s.containerCowOverflow = true;
                }
            }
            return false;
        }
        ContainerSnapshot cs = new ContainerSnapshot(copied);
        for (SidecarSnapshot s : snapshots.values()) {
            if (s.containerCowOverflow || s.containers.containsKey(key)) {
                continue;
            }
            if (s.containers.size() >= MAX_COW_CONTAINERS_PER_SNAPSHOT) {
                s.containerCowOverflow = true;
                continue;
            }
            s.containers.put(key, cs);
            cs.refCount++;
        }
        if (cs.refCount > 0) {
            totalCowSlots += copied.length;
            return true;
        }
        return false;
    }

    /**
     * Captures the live contents of every container that {@code target} is about to overwrite into
     * any other retained snapshot that has not yet captured that key. Gated on
     * {@code snapshots.size() > 1} (not {@code blockSeq}) so branching rewinds across snapshots
     * with zero {@code MarrowBlock} changes never dupe or void items.
     */
    void preserveContainersBeforeRewind(
        SidecarSnapshot target,
        Function<PortMirrorContainer.SyncTracker.BlockKey, Container> resolver
    ) {
        if (snapshots.size() <= 1 || target == null || target.containers.isEmpty() || resolver == null) {
            return;
        }
        for (PortMirrorContainer.SyncTracker.BlockKey key : target.containers.keySet()) {
            Container cur = resolver.apply(key);
            if (cur != null) {
                captureContainerIfAbsent(key.dim(), key.pos64(), cur);
            }
        }
    }

    /**
     * Eagerly snapshots {@code container} into the single snapshot {@code snapshotId} (never
     * retroactively backfilling older snapshots). Reuses an existing identical
     * {@link ContainerSnapshot} from the most recent snapshot that holds {@code (dim, pos64)} so
     * unchanged {@code portSync}-published containers consume zero extra CoW slots.
     */
    public boolean captureContainerForSnapshot(long snapshotId, int dim, long pos64, Container container) {
        if (!hasSnapshots || replaying || container == null) {
            return false;
        }
        if (container instanceof RandomizableContainer rc && rc.getLootTable() != null) {
            return false;
        }
        SidecarSnapshot target = snapshots.get(Long.valueOf(snapshotId));
        if (target == null || target.containerCowOverflow) {
            return false;
        }
        PortMirrorContainer.SyncTracker.BlockKey key = new PortMirrorContainer.SyncTracker.BlockKey(dim, pos64);
        if (target.containers.containsKey(key)) {
            return false;
        }
        int size = container.getContainerSize();
        if (size <= 0) {
            return false;
        }
        if (target.containers.size() >= MAX_COW_CONTAINERS_PER_SNAPSHOT) {
            target.containerCowOverflow = true;
            return false;
        }
        ContainerSnapshot reusable = findLatestMatchingContainer(key, container, size);
        if (reusable != null) {
            target.containers.put(key, reusable);
            reusable.refCount++;
            return true;
        }
        if (totalCowSlots > MAX_COW_TOTAL_SLOTS - size) {
            target.containerCowOverflow = true;
            return false;
        }
        ContainerSnapshot cs = new ContainerSnapshot(copyContainerSlots(container));
        cs.refCount = 1;
        target.containers.put(key, cs);
        totalCowSlots += size;
        return true;
    }

    private ContainerSnapshot findLatestMatchingContainer(
        PortMirrorContainer.SyncTracker.BlockKey key,
        Container live,
        int size
    ) {
        ContainerSnapshot latest = null;
        for (SidecarSnapshot s : snapshots.values()) {
            ContainerSnapshot cs = s.containers.get(key);
            if (cs != null) {
                latest = cs;
            }
        }
        if (latest == null || latest.slots.length != size) {
            return null;
        }
        for (int i = 0; i < size; i++) {
            ItemStack a = latest.slots[i] != null ? latest.slots[i] : ItemStack.EMPTY;
            ItemStack b = live.getItem(i);
            if (b == null) {
                b = ItemStack.EMPTY;
            }
            if (!ItemStack.matches(a, b)) {
                return null;
            }
        }
        return latest;
    }

    /**
     * Resolves the single-block {@link BlockEntity} {@link Container} at {@code pos} (never a
     * merged {@code CompoundContainer}, so each half of a double chest is tracked at its own
     * canonical coordinate). Returns {@code null} for unopened loot containers, Marrow blocks, or
     * {@link WorldlyContainerHolder} blocks (for example {@code ComposterBlock}, whose synthetic
     * container {@code setChanged()} calls {@code empty}/{@code addLayer} and corrupts block state
     * on rewind).
     */
    static Container resolveSingleContainer(ServerLevel lvl, BlockPos pos) {
        if (lvl == null || pos == null) {
            return null;
        }
        LevelChunk chunk = lvl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir()) {
            return null;
        }
        Block block = state.getBlock();
        if (block instanceof MarrowBlockBases.MarrowBlockRef || block instanceof WorldlyContainerHolder) {
            return null;
        }
        if (!state.hasBlockEntity()) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof Container container) || be.isRemoved()) {
            return null;
        }
        if (be instanceof RandomizableContainer rc && rc.getLootTable() != null) {
            return null;
        }
        return container;
    }

    // -------------------------------------------------------------------------
    // JSON parsing & validation helpers
    // -------------------------------------------------------------------------

    /** Parses a UTF-8 JSON {@code QUERY_TIMELINE_ACTION} ({@code 28}) payload, or {@code null}. */
    static TimelineAction parseActionJson(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > 65_536) {
            return null;
        }
        try {
            String text = new String(raw, StandardCharsets.UTF_8);
            JsonElement elem = JsonParser.parseString(text);
            if (!elem.isJsonObject()) {
                return null;
            }
            JsonObject obj = elem.getAsJsonObject();
            JsonElement opEl = obj.get("op");
            if (opEl == null || !opEl.isJsonPrimitive() || !opEl.getAsJsonPrimitive().isString()) {
                return null;
            }
            String op = opEl.getAsString();
            if (op.isEmpty()) {
                return null;
            }
            long id = readOptionalNonNegLong(obj, "id", 0L);
            long ticks = readOptionalNonNegLong(obj, "ticks", 0L);
            long maxMs = readOptionalNonNegLong(obj, "max_ms", 0L);
            if (id < 0L || ticks < 0L || maxMs < 0L) {
                return null;
            }
            String label = "";
            JsonElement lblEl = obj.get("label");
            if (lblEl != null && !lblEl.isJsonNull()) {
                if (!lblEl.isJsonPrimitive() || !lblEl.getAsJsonPrimitive().isString()) {
                    return null;
                }
                label = sanitizeLabel(lblEl.getAsString());
            }
            boolean exact = false;
            JsonElement exEl = obj.get("exact");
            if (exEl != null && !exEl.isJsonNull()) {
                if (!exEl.isJsonPrimitive() || !exEl.getAsJsonPrimitive().isBoolean()) {
                    return null;
                }
                exact = exEl.getAsBoolean();
            }
            return new TimelineAction(op, id, ticks, maxMs, label, exact);
        } catch (JsonParseException | IllegalStateException | NumberFormatException ex) {
            return null;
        }
    }

    /** Parses the subset of {@code QUERY_TIMELINE_JSON} ({@code 27}) needed by this sidecar. */
    static TimelineStatus parseTimelineStatus(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return null;
        }
        try {
            JsonElement elem = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!elem.isJsonObject()) {
                return null;
            }
            JsonObject obj = elem.getAsJsonObject();
            Set<Long> ids = new HashSet<>();
            JsonElement snapsEl = obj.get("snapshots");
            if (snapsEl != null && snapsEl.isJsonArray()) {
                JsonArray arr = snapsEl.getAsJsonArray();
                for (JsonElement item : arr) {
                    if (item != null && item.isJsonObject()) {
                        long id = readOptionalNonNegLong(item.getAsJsonObject(), "id", -1L);
                        if (id >= 1L) {
                            ids.add(Long.valueOf(id));
                        }
                    }
                }
            }
            String pendingMode = "off";
            long pendingTicks = 0L;
            boolean phChanged = false;
            JsonElement pcEl = obj.get("pending_catchup");
            if (pcEl != null && pcEl.isJsonObject()) {
                JsonObject pc = pcEl.getAsJsonObject();
                pendingTicks = Math.max(0L, readOptionalNonNegLong(pc, "ticks", 0L));
                JsonElement mEl = pc.get("mode");
                if (mEl != null && mEl.isJsonPrimitive() && mEl.getAsJsonPrimitive().isString()) {
                    pendingMode = mEl.getAsString();
                }
                JsonElement phEl = pc.get("pack_hash_changed");
                if (phEl != null && phEl.isJsonPrimitive() && phEl.getAsJsonPrimitive().isBoolean()) {
                    phChanged = phEl.getAsBoolean();
                }
            }
            JsonElement ajEl = obj.get("active_job");
            boolean hasActive = ajEl != null && ajEl.isJsonObject();
            long pendingFlush = Math.max(0L, readOptionalNonNegLong(obj, "pending_flush_cmds", 0L));
            return new TimelineStatus(ids, pendingMode, pendingTicks, phChanged, hasActive, pendingFlush);
        } catch (JsonParseException | IllegalStateException | NumberFormatException ex) {
            return null;
        }
    }

    private static long readOptionalNonNegLong(JsonObject obj, String key, long fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return -1L;
        }
        long v = el.getAsLong();
        return v < 0L ? -1L : v;
    }

    static String sanitizeLabel(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String trimmed = raw.trim();
        StringBuilder sb = new StringBuilder(Math.min(trimmed.length(), MAX_LABEL_BYTES));
        int utf8Bytes = 0;
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x20 || cp == 0x7F) {
                continue;
            }
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (utf8Bytes + cpBytes > MAX_LABEL_BYTES) {
                break;
            }
            sb.appendCodePoint(cp);
            utf8Bytes += cpBytes;
        }
        return sb.toString();
    }

    static boolean isValidHex(String s) {
        if (s == null || s.isEmpty() || s.length() > 128) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static long clampBudget(long raw, long fallback) {
        if (raw <= 0L) {
            return fallback;
        }
        return Math.min(MAX_BUDGET_MS, raw);
    }

    private static BlockPos unpackPos(long pos64) {
        return new BlockPos(
            WorldEventGate.unpackX(pos64),
            WorldEventGate.unpackY(pos64),
            WorldEventGate.unpackZ(pos64)
        );
    }

    /** Test-only helper exposing a snapshot's stored CoW container entry. */
    ContainerSnapshot containerSnapshotForTest(long snapId, int dim, long pos64) {
        SidecarSnapshot s = snapshots.get(Long.valueOf(snapId));
        return s != null ? s.containers.get(new PortMirrorContainer.SyncTracker.BlockKey(dim, pos64)) : null;
    }

    /** Test-only helper exposing the number of queued {@code preStateHints}. */
    int preStateHintCountForTest() {
        return preStateHints.size();
    }
}
