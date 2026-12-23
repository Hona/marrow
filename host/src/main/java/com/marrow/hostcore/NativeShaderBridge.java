package com.marrow.hostcore;

import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

/**
 * Bidirectional shader synchronization bridge between Java host render state
 * ({@link ShaderGbufferBridge}, {@link HostCoreRuntime}) and the native Marrow runtime
 * ({@link NativeBackend}).
 *
 * <p>Handles two complementary transfers with reusable scratch buffers (zero per-frame heap
 * allocation in steady state):
 * <ol>
 *   <li><b>Host -> Native ({@code MSFU}):</b> serializes
 *       {@link ShaderGbufferBridge#getUniforms()} via
 *       {@link ShaderFrameUniforms#serializeToLittleEndian(byte[], int)} ({@value #MSFU_BYTES} B)
 *       into reusable {@code byte[992]}, direct {@link ByteBuffer}, and aligned
 *       {@link OffHeapRegion} storage, deduplicating identical frames and forwarding changes
 *       only when {@link ShaderGbufferBridge#isEnabled()} is {@code true} (either through an
 *       optional zero-copy {@link MsfuSink} or via lowercase hex on
 *       {@link NativeBackend#setConfig(long, String, String)} with key
 *       {@value #CFG_SHADER_MSFU_HEX}).</li>
 *   <li><b>Native -> Host ({@code QUERY_SHADER_STATE}):</b> queries and parses the fixed
 *       {@value #SHADER_STATE_BYTES}-byte little-endian binary state record
 *       ({@code enabled: u8, flags: u8, shadow_res: u16, gbuffer_fbo: i32, shadow_fbo: i32,
 *       depthtex1: i32, stage_programs[27]: i32}) and calls
 *       {@link HostCoreRuntime#setGbufferShaderPrograms} only when active state, flags, FBO
 *       handles, shadow resolution, or stage program bindings change. Cleanly disables on
 *       {@code Off} or empty/unavailable queries.</li>
 * </ol>
 */
public final class NativeShaderBridge {

    // -----------------------------------------------------------------------
    // Wire constants
    // -----------------------------------------------------------------------

    /** Byte size of the serialized {@code "MSFU"} uniform snapshot (992 B). */
    public static final int MSFU_BYTES = ShaderFrameUniforms.SERIALIZED_BYTES;

    /** Lowercase hexadecimal character length representing one {@code MSFU} snapshot (1984 chars). */
    public static final int MSFU_HEX_CHARS = MSFU_BYTES * 2;

    /** Default {@code marrow_set_config} key used to stream hex-encoded {@code MSFU} snapshots. */
    public static final String CFG_SHADER_MSFU_HEX = "shader.msfu_hex";

    /**
     * Default {@code marrow_query} kind reading the 124-byte native shader state snapshot
     * (immediately following {@link HostCoreRuntime#QUERY_ABI_SCHEMA_HASH} = {@code 13}).
     */
    public static final long QUERY_SHADER_STATE = HostAbi.QUERY_SHADER_STATE;

    /** Number of {@code i32} stage program slots in {@link #QUERY_SHADER_STATE} (27). */
    public static final int SHADER_STATE_STAGE_COUNT = HostAbi.SHADER_STATE_STAGE_COUNT;

    /** Byte size of the {@link #QUERY_SHADER_STATE} header before {@code stage_programs[27]} (16 B). */
    public static final int SHADER_STATE_HEADER_BYTES = HostAbi.SHADER_STATE_OFF_STAGE_PROGRAMS;

    /** Total byte size of a valid {@link #QUERY_SHADER_STATE} payload (16 + 27 * 4 = 124 B). */
    public static final int SHADER_STATE_BYTES = HostAbi.SHADER_STATE_WIRE_BYTES;

    /** Byte offset of {@code enabled: u8} ({@code 0} = off, non-zero = enabled). */
    public static final int OFF_ENABLED = HostAbi.SHADER_STATE_OFF_ENABLED;

    /** Byte offset of {@code flags: u8} (semantic {@link HostAbi} {@code SHADER_STATE_FLAG_*} bitmask). */
    public static final int OFF_FLAGS = HostAbi.SHADER_STATE_OFF_FLAGS;

    /** Alias for {@link #OFF_FLAGS} retained for existing callers. */
    public static final int OFF_PAD = HostAbi.SHADER_STATE_OFF_FLAGS;

    /** Byte offset of {@code shadow_res: u16} (little-endian unsigned texel dimension). */
    public static final int OFF_SHADOW_RES = HostAbi.SHADER_STATE_OFF_SHADOW_RES;

    /** Byte offset of {@code gbuffer_fbo: i32} (little-endian OpenGL FBO name). */
    public static final int OFF_GBUFFER_FBO = HostAbi.SHADER_STATE_OFF_GBUFFER_FBO;

    /** Byte offset of {@code shadow_fbo: i32} (little-endian OpenGL FBO name). */
    public static final int OFF_SHADOW_FBO = HostAbi.SHADER_STATE_OFF_SHADOW_FBO;

    /** Byte offset of {@code depthtex1: i32} (little-endian OpenGL texture name). */
    public static final int OFF_DEPTHTEX1 = HostAbi.SHADER_STATE_OFF_DEPTHTEX1;

    /** Byte offset of {@code stage_programs[27]: i32} (little-endian OpenGL program names). */
    public static final int OFF_STAGE_PROGRAMS = HostAbi.SHADER_STATE_OFF_STAGE_PROGRAMS;

    /**
     * {@code ShaderStateWire.flags} bit 0: shadow pass is active (matches
     * {@code SHADER_STATE_FLAG_SHADOW = 1} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_SHADOW = HostAbi.SHADER_STATE_FLAG_SHADOW;

    /**
     * {@code ShaderStateWire.flags} bit 1: gbuffers passes are active (matches
     * {@code SHADER_STATE_FLAG_GBUFFERS = 2} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_GBUFFERS = HostAbi.SHADER_STATE_FLAG_GBUFFERS;

    /**
     * {@code ShaderStateWire.flags} bit 2: {@code depthtex0 -> depthtex1} snapshot requested
     * (matches {@code SHADER_STATE_FLAG_DEPTH_SNAPSHOT = 4} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_DEPTHTEX1 = HostAbi.SHADER_STATE_FLAG_DEPTH_SNAPSHOT;

    /** Alias for {@link #FLAG_DEPTHTEX1} matching {@link HostAbi#SHADER_STATE_FLAG_DEPTH_SNAPSHOT}. */
    public static final int FLAG_DEPTH_SNAPSHOT = HostAbi.SHADER_STATE_FLAG_DEPTH_SNAPSHOT;

    /**
     * {@code ShaderStateWire.flags} bit 3: active shaderpack suppresses vanilla clouds (matches
     * {@code SHADER_STATE_FLAG_SUPPRESS_CLOUDS = 8} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_SUPPRESS_CLOUDS = HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS;

    /**
     * {@code ShaderStateWire.flags} bit 4 ({@code 0x10}): active shaderpack disables vanilla
     * directional face lighting ({@code oldLighting = false}).
     */
    public static final int FLAG_OLD_LIGHTING_DISABLED = 1 << 4;

    /**
     * {@code ShaderStateWire.flags} bit 5 ({@code 0x20}): active shaderpack enables the separate
     * ambient occlusion vertex channel ({@code separateAo = true}).
     */
    public static final int FLAG_SEPARATE_AO = 1 << 5;

    private static final int FLAG_LIGHTING_MASK = FLAG_OLD_LIGHTING_DISABLED | FLAG_SEPARATE_AO;

    /**
     * Minimum readable {@code HostFrame} byte length required by
     * {@link #populateUniformsFromHostFrame(OffHeapRegion, ShaderFrameUniforms)}
     * (covers through {@link HostAbi#HF_GBUFFER_PROJ} inclusive).
     */
    public static final long MIN_HOST_FRAME_UNIFORM_BYTES = HostAbi.HF_GBUFFER_PROJ + 64L;

    private static final float MATRIX_IDENTITY_EPS = 1.0e-5f;
    private static final double MATRIX_INVERSE_TOL = 1.0e-2d;
    private static final float MAX_DEPTH_FAR = 1_000_000.0f;
    private static final float MAX_RENDER_DISTANCE_BLOCKS = 4096.0f;
    private static final float SUN_ANGLE_UNSET_EPS = 1.0e-5f;
    private static final long TICKS_PER_DAY = 24000L;
    private static final double FRAME_TIME_COUNTER_WRAP_SEC = 3600.0d;
    private static final int MAX_EYE_LIGHT = 240;
    private static final int INITIAL_AUTO_POPULATED_CAPACITY = 4;

    private static final class AutoPopulatedEntry extends WeakReference<ShaderFrameUniforms> {
        final float[] modelView = new float[16];
        final float[] projection = new float[16];
        final int identityHash;

        AutoPopulatedEntry(ShaderFrameUniforms uniforms, ReferenceQueue<ShaderFrameUniforms> queue) {
            super(uniforms, queue);
            this.identityHash = System.identityHashCode(uniforms);
        }

        void snapshot(ShaderFrameUniforms uniforms) {
            System.arraycopy(uniforms.gbufferModelView, 0, modelView, 0, 16);
            System.arraycopy(uniforms.gbufferProjection, 0, projection, 0, 16);
        }

        boolean matches(ShaderFrameUniforms uniforms) {
            return Arrays.equals(uniforms.gbufferModelView, modelView)
                    && Arrays.equals(uniforms.gbufferProjection, projection);
        }
    }

    private static final char[] HEX_LOWER = new char[] {
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    };

    private static final class HostFrameScratch {
        final float[] proj = new float[16];
        final float[] mv = new float[16];
        final float[] inv = new float[16];
        final double[] invert32 = new double[32];
        final float[] nearFar = new float[2];
    }

    private static final ThreadLocal<HostFrameScratch> STATIC_HOST_FRAME_SCRATCH =
            new ThreadLocal<HostFrameScratch>() {
                @Override
                protected HostFrameScratch initialValue() {
                    return new HostFrameScratch();
                }
            };

    // -----------------------------------------------------------------------
    // Callback interfaces
    // -----------------------------------------------------------------------

    /**
     * Optional zero-copy destination for serialized 992-byte {@code MSFU} uniform snapshots.
     * When installed via {@link #setMsfuSink(MsfuSink)}, bypasses hex encoding and
     * {@link NativeBackend#setConfig(long, String, String)}.
     */
    @FunctionalInterface
    public interface MsfuSink {
        /**
         * Receives a 992-byte {@code MSFU} packet. {@code directView} is flipped to
         * {@code [0, length)} over the reusable direct buffer; {@code offHeapAddr} is the native
         * address of the aligned off-heap mirror or {@code 0L} when unavailable.
         *
         * @return {@code true} if the snapshot was accepted (updates deduplication state).
         */
        boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr);
    }

    /** Receiver mirroring {@link HostCoreRuntime#setGbufferShaderPrograms}. */
    @FunctionalInterface
    public interface StateTarget {
        void apply(
                boolean enabled,
                int[] stagePrograms,
                int gbufferFbo,
                int shadowFbo,
                int shadowRes,
                int mainColorTex,
                int mainDepthTex,
                int depthTex1);
    }

    /**
     * Optional listener notified outside internal locks whenever the effective lighting flags
     * ({@link #FLAG_OLD_LIGHTING_DISABLED} and {@link #FLAG_SEPARATE_AO}) change, including when
     * cleared to {@code (false, false)} on disable or {@link #reset()}.
     */
    @FunctionalInterface
    public interface LightingFlagsListener {
        void onLightingFlagsChanged(boolean oldLightingDisabled, boolean separateAoEnabled);
    }

    // -----------------------------------------------------------------------
    // Decoded QUERY_SHADER_STATE record (124 B)
    // -----------------------------------------------------------------------

    /**
     * Mutable container representing one decoded 124-byte {@link #QUERY_SHADER_STATE} payload.
     */
    public static final class ShaderState {
        private boolean enabled;
        private int flags;
        private int shadowRes;
        private int gbufferFbo;
        private int shadowFbo;
        private int depthTex1;
        private final int[] stagePrograms = new int[SHADER_STATE_STAGE_COUNT];

        /** Creates a zeroed (disabled) shader state container. */
        public ShaderState() {
        }

        public boolean enabled() {
            return enabled;
        }

        /** Returns the unsigned {@code ShaderStateWire.flags} byte ({@code 0..255}). */
        public int flags() {
            return flags;
        }

        /** Returns {@code true} when {@link #FLAG_OLD_LIGHTING_DISABLED} (bit 4) is set in {@link #flags()}. */
        public boolean oldLightingDisabled() {
            return (flags & FLAG_OLD_LIGHTING_DISABLED) != 0;
        }

        /** Returns {@code true} when {@link #FLAG_SEPARATE_AO} (bit 5) is set in {@link #flags()}. */
        public boolean separateAoEnabled() {
            return (flags & FLAG_SEPARATE_AO) != 0;
        }

        /** Alias for {@link #flags()} retained for existing callers. */
        public int pad() {
            return flags;
        }

        public int shadowRes() {
            return shadowRes;
        }

        public int gbufferFbo() {
            return gbufferFbo;
        }

        public int shadowFbo() {
            return shadowFbo;
        }

        public int depthTex1() {
            return depthTex1;
        }

        /** Returns the program ID for {@code stage} ({@code 0..26}). */
        public int stageProgram(int stage) {
            if (stage < 0 || stage >= SHADER_STATE_STAGE_COUNT) {
                throw new IndexOutOfBoundsException("stage out of range: " + stage);
            }
            return stagePrograms[stage];
        }

        /** Returns a defensive copy of {@code stage_programs[27]}. */
        public int[] stageProgramsCopy() {
            return stagePrograms.clone();
        }

        /** Copies all 27 stage program IDs into {@code dst} (length {@code >= 27}). */
        public void copyStagePrograms(int[] dst) {
            if (dst == null || dst.length < SHADER_STATE_STAGE_COUNT) {
                throw new IllegalArgumentException("dst must have length >= " + SHADER_STATE_STAGE_COUNT);
            }
            System.arraycopy(stagePrograms, 0, dst, 0, SHADER_STATE_STAGE_COUNT);
        }

        /** Resets all fields to disabled/zero. */
        public void clear() {
            this.enabled = false;
            this.flags = 0;
            this.shadowRes = 0;
            this.gbufferFbo = 0;
            this.shadowFbo = 0;
            this.depthTex1 = 0;
            Arrays.fill(this.stagePrograms, 0);
        }

        /** Copies every field from {@code other} into this instance. */
        public void copyFrom(ShaderState other) {
            Objects.requireNonNull(other, "other");
            this.enabled = other.enabled;
            this.flags = other.flags;
            this.shadowRes = other.shadowRes;
            this.gbufferFbo = other.gbufferFbo;
            this.shadowFbo = other.shadowFbo;
            this.depthTex1 = other.depthTex1;
            System.arraycopy(other.stagePrograms, 0, this.stagePrograms, 0, SHADER_STATE_STAGE_COUNT);
        }

        /**
         * Returns {@code true} when semantic shader state matches {@code other}, including
         * {@code flags}.
         */
        public boolean sameAs(ShaderState other) {
            if (other == null) {
                return false;
            }
            if (this.enabled != other.enabled
                    || this.flags != other.flags
                    || this.shadowRes != other.shadowRes
                    || this.gbufferFbo != other.gbufferFbo
                    || this.shadowFbo != other.shadowFbo
                    || this.depthTex1 != other.depthTex1) {
                return false;
            }
            return Arrays.equals(this.stagePrograms, other.stagePrograms);
        }

        /** Parses a 124-byte {@link #QUERY_SHADER_STATE} buffer starting at offset 0. */
        public static ShaderState parse(byte[] raw) {
            return parse(raw, 0);
        }

        /** Parses a 124-byte {@link #QUERY_SHADER_STATE} buffer starting at {@code offset}. */
        public static ShaderState parse(byte[] raw, int offset) {
            if (raw == null) {
                throw new IllegalArgumentException("raw must not be null");
            }
            ShaderState out = new ShaderState();
            if (!parseInto(raw, offset, raw.length - offset, out)) {
                throw new IllegalArgumentException(
                        "Invalid QUERY_SHADER_STATE slice: offset=" + offset
                                + ", available=" + (raw.length - offset)
                                + ", required=" + SHADER_STATE_BYTES);
            }
            return out;
        }

        /**
         * Decodes {@code raw[offset .. offset + SHADER_STATE_BYTES)} into {@code dst} via
         * {@link HostAbi#unpackShaderState(byte[], int, int)}. Negative FBO/texture/program
         * handles are clamped to {@code 0}.
         *
         * @return {@code true} if the slice is valid and {@code dst} was populated.
         */
        public static boolean parseInto(byte[] raw, int offset, int length, ShaderState dst) {
            if (raw == null || dst == null || offset < 0 || length < HostAbi.SHADER_STATE_WIRE_BYTES
                    || offset > raw.length - HostAbi.SHADER_STATE_WIRE_BYTES
                    || length > raw.length - offset) {
                return false;
            }
            HostAbi.ShaderStateWire wire = HostAbi.unpackShaderState(
                    raw, offset, HostAbi.SHADER_STATE_WIRE_BYTES);
            if (wire == null) {
                return false;
            }
            dst.enabled = wire.isEnabled();
            dst.flags = wire.flags;
            dst.shadowRes = wire.shadowRes;
            dst.gbufferFbo = Math.max(0, wire.gbufferFbo);
            dst.shadowFbo = Math.max(0, wire.shadowFbo);
            dst.depthTex1 = Math.max(0, wire.depthtex1);
            for (int i = 0; i < HostAbi.SHADER_STATE_STAGE_COUNT; i++) {
                dst.stagePrograms[i] = Math.max(0, wire.stagePrograms[i]);
            }
            return true;
        }

        /**
         * Encodes a shader state record into a freshly allocated 124-byte array, inferring
         * {@link #FLAG_SHADOW}, {@link #FLAG_GBUFFERS}, and {@link #FLAG_DEPTHTEX1} from non-zero
         * handles when {@code enabled} is {@code true}. Use the 9-argument overload to encode an
         * explicit {@code flags} byte (for example composite-only mode with {@code flags == 8}).
         */
        public static byte[] encode(
                boolean enabled,
                int shadowRes,
                int gbufferFbo,
                int shadowFbo,
                int depthTex1,
                int[] stagePrograms) {
            int flags = 0;
            if (enabled) {
                if (shadowFbo > 0) {
                    flags |= FLAG_SHADOW;
                }
                if (gbufferFbo > 0) {
                    flags |= FLAG_GBUFFERS;
                }
                if (depthTex1 > 0) {
                    flags |= FLAG_DEPTHTEX1;
                }
            }
            byte[] out = new byte[SHADER_STATE_BYTES];
            encode(enabled, flags, shadowRes, gbufferFbo, shadowFbo, depthTex1, stagePrograms, out, 0);
            return out;
        }

        /**
         * Encodes a shader state record into {@code dst[offset .. offset + 124)} and returns
         * {@value #SHADER_STATE_BYTES}.
         */
        public static int encode(
                boolean enabled,
                int flags,
                int shadowRes,
                int gbufferFbo,
                int shadowFbo,
                int depthTex1,
                int[] stagePrograms,
                byte[] dst,
                int offset) {
            if (dst == null || offset < 0 || dst.length - offset < SHADER_STATE_BYTES) {
                throw new IllegalArgumentException(
                        "dst must have at least " + SHADER_STATE_BYTES + " bytes from offset " + offset);
            }
            if (shadowRes < 0 || shadowRes > 0xFFFF) {
                throw new IllegalArgumentException("shadowRes must fit in u16 [0, 65535]: " + shadowRes);
            }
            int[] stages = stagePrograms;
            if (stages != null && stages.length != HostAbi.SHADER_STATE_STAGE_COUNT) {
                stages = new int[HostAbi.SHADER_STATE_STAGE_COUNT];
                System.arraycopy(stagePrograms, 0, stages, 0,
                        Math.min(stagePrograms.length, HostAbi.SHADER_STATE_STAGE_COUNT));
            }
            int written = HostAbi.packShaderState(
                    enabled, flags, shadowRes, gbufferFbo, shadowFbo, depthTex1, stages, dst, offset);
            if (written != HostAbi.SHADER_STATE_WIRE_BYTES) {
                throw new IllegalStateException("Failed to pack QUERY_SHADER_STATE payload");
            }
            return written;
        }
    }

    // -----------------------------------------------------------------------
    // Instance state (reusable zero-alloc scratch buffers)
    // -----------------------------------------------------------------------

    private static final int PIPELINE_UNSET = 0;
    private static final int PIPELINE_INACTIVE = 1;
    private static final int PIPELINE_ACTIVE = 2;

    private static final int SYNC_NONE = 0;
    private static final int SYNC_APPLIED = 1;
    private static final int SYNC_APPLIED_PUSH_DEFERRED = 2;

    /** Immutable lighting-flag notification dispatched outside internal locks. */
    private static final class LightingDispatch {
        final LightingFlagsListener listener;
        final boolean oldLightingDisabled;
        final boolean separateAoEnabled;

        LightingDispatch(
                LightingFlagsListener listener,
                boolean oldLightingDisabled,
                boolean separateAoEnabled) {
            this.listener = listener;
            this.oldLightingDisabled = oldLightingDisabled;
            this.separateAoEnabled = separateAoEnabled;
        }

        void notifyListener() {
            listener.onLightingFlagsChanged(oldLightingDisabled, separateAoEnabled);
        }
    }

    /**
     * Commit-ordered state-change queue node drained by a single caller outside internal locks
     * (zero allocation on steady state).
     */
    private static final class StateDispatch {
        final boolean hasStateApply;
        final boolean enabled;
        final int[] stagePrograms;
        final int gbufferFbo;
        final int shadowFbo;
        final int shadowRes;
        final int depthTex1;
        final int depthSnapshotFbo;
        final HostCoreRuntime runtime;
        final StateTarget target;
        final int mainColorTex;
        final int mainDepthTex;
        final LightingDispatch lighting;
        final boolean pushUniformsAfterApply;
        final boolean bindingsChanged;
        StateDispatch next;

        StateDispatch(
                boolean hasStateApply,
                boolean enabled,
                int[] stagePrograms,
                int gbufferFbo,
                int shadowFbo,
                int shadowRes,
                int depthTex1,
                int depthSnapshotFbo,
                HostCoreRuntime runtime,
                StateTarget target,
                int mainColorTex,
                int mainDepthTex,
                LightingDispatch lighting,
                boolean pushUniformsAfterApply,
                boolean bindingsChanged) {
            this.hasStateApply = hasStateApply;
            this.enabled = enabled;
            this.stagePrograms = stagePrograms;
            this.gbufferFbo = gbufferFbo;
            this.shadowFbo = shadowFbo;
            this.shadowRes = shadowRes;
            this.depthTex1 = depthTex1;
            this.depthSnapshotFbo = depthSnapshotFbo;
            this.runtime = runtime;
            this.target = target;
            this.mainColorTex = mainColorTex;
            this.mainDepthTex = mainDepthTex;
            this.lighting = lighting;
            this.pushUniformsAfterApply = pushUniformsAfterApply;
            this.bindingsChanged = bindingsChanged;
        }

        static StateDispatch disable(
                HostCoreRuntime runtime, StateTarget target, LightingDispatch lighting) {
            return new StateDispatch(
                    true, false, null, 0, 0, 0, 0, 0, runtime, target, 0, 0, lighting, false, true);
        }

        static StateDispatch lightingOnly(LightingDispatch lighting) {
            return new StateDispatch(
                    false, false, null, 0, 0, 0, 0, 0, null, null, 0, 0, lighting, false, false);
        }

        void apply() {
            if (enabled) {
                int mc = Math.max(0, mainColorTex);
                int md = Math.max(0, mainDepthTex);
                if (runtime != null) {
                    // QUERY_SHADER_STATE carries a dense, natively resolved stage_programs[27]
                    // table where zero means intentionally absent. Pass stageProgramsFullyResolved
                    // explicitly so deferred draining never reads a restored false flag.
                    runtime.setGbufferShaderPrograms(
                            true, stagePrograms, gbufferFbo, shadowFbo, shadowRes,
                            mc, md, depthTex1, depthSnapshotFbo, true);
                } else if (target != null) {
                    target.apply(true, stagePrograms, gbufferFbo, shadowFbo, shadowRes, mc, md, depthTex1);
                }
            } else if (runtime != null) {
                runtime.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0, 0, false);
            } else if (target != null) {
                target.apply(false, null, 0, 0, 0, 0, 0, 0);
            }
        }
    }

    // Allocation-free commit outcome sentinels; any other StateDispatch reference is an enqueued
    // enable node whose caller requested a deferred uniform push when drained elsewhere.
    private static final StateDispatch OUTCOME_NONE = StateDispatch.lightingOnly(null);
    private static final StateDispatch OUTCOME_LIGHTING = StateDispatch.lightingOnly(null);
    private static final StateDispatch OUTCOME_APPLIED = StateDispatch.lightingOnly(null);

    private final HostDiagRing diag;
    // Strict lock hierarchy: runtime/caller -> queryLock -> uniformLock -> stateLock.
    // stateLock is strictly a leaf lock; StateTarget/HostCoreRuntime/LightingFlagsListener
    // callbacks and queryBytes are always invoked outside queryLock, uniformLock, and stateLock.
    private final Object queryLock = new Object();
    private final Object uniformLock = new Object();
    private final Object stateLock = new Object();

    private final byte[] scratchMsfu = new byte[MSFU_BYTES];
    private final byte[] lastSentMsfu = new byte[MSFU_BYTES];
    private final ByteBuffer directMsfu = ByteBuffer.allocateDirect(MSFU_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    private final char[] hexChars = new char[MSFU_HEX_CHARS];
    private final byte[] scratchQuery = new byte[SHADER_STATE_BYTES];

    private final ShaderState parsedState = new ShaderState();
    private final ShaderState appliedState = new ShaderState();
    private int appliedFlags;
    private int appliedDepthSnapshotFbo;
    private boolean forceStateReapply;
    private long stateGeneration;
    private volatile boolean suppressVanillaClouds;
    private volatile boolean appliedPipelineActive;
    private volatile int pipelineState = PIPELINE_UNSET;
    // FIFO transition queue guarded by stateLock; drained outside locks by one caller at a time.
    private StateDispatch dispatchHead;
    private StateDispatch dispatchTail;
    private boolean dispatchDraining;
    private volatile boolean dispatchPending;

    private NativeBackend offHeapBackend;
    private OffHeapRegion offHeapMsfu;
    private OffHeapRegion offHeapQuery;

    private final HostFrameScratch hostFrameScratch = new HostFrameScratch();
    private final ReferenceQueue<ShaderFrameUniforms> autoPopulatedQueue =
            new ReferenceQueue<ShaderFrameUniforms>();
    private AutoPopulatedEntry[] autoPopulatedTable;
    private int autoPopulatedCount;

    private String configKey = CFG_SHADER_MSFU_HEX;
    private volatile long queryKind = QUERY_SHADER_STATE;
    private boolean deduplicateUniforms = true;
    private boolean requirePopulatedProjection;
    private MsfuSink msfuSink;
    private LightingFlagsListener lightingFlagsListener;

    private boolean hasLastSentMsfu;
    private WeakReference<Object> lastSentDestination;
    private boolean lastSentViaSink;
    private long uniformCacheRevision;
    private int uniformDispatchDepth;
    volatile Runnable afterAutoPopulateLookupForTest;
    volatile Runnable beforeDrainDispatchesForTest;
    private boolean warnedInvalidMatrix;
    private boolean warnedIdentityProjection;
    private boolean warnedAutoPopulateFailed;
    private volatile boolean hasAppliedState;
    private long uniformPushCount;
    private long uniformSkipCount;
    private long uniformFailCount;
    private long stateQueryCount;
    private long stateApplyCount;

    /** Creates a bridge without a diagnostic ring. */
    public NativeShaderBridge() {
        this(null);
    }

    /** Creates a bridge recording transfer and framing warnings to {@code diag}. */
    public NativeShaderBridge(HostDiagRing diag) {
        this.diag = diag;
    }

    /** Sets the {@code setConfig} key used when sending hex-encoded {@code MSFU} packets. */
    public void setConfigKey(String configKey) {
        if (configKey == null || configKey.isEmpty()) {
            throw new IllegalArgumentException("configKey must not be null or empty");
        }
        synchronized (uniformLock) {
            if (!this.configKey.equals(configKey)) {
                this.configKey = configKey;
                if (!this.lastSentViaSink || this.msfuSink == null) {
                    this.lastSentDestination = null;
                    this.lastSentViaSink = false;
                    this.uniformCacheRevision++;
                }
            }
        }
    }

    public String configKey() {
        synchronized (uniformLock) {
            return configKey;
        }
    }

    /** Sets the {@code marrow_query} kind used to fetch shader state (default {@value #QUERY_SHADER_STATE}). */
    public void setQueryKind(long queryKind) {
        if (queryKind <= 0L) {
            throw new IllegalArgumentException("queryKind must be positive: " + queryKind);
        }
        this.queryKind = queryKind;
    }

    public long queryKind() {
        return queryKind;
    }

    /** Controls whether identical consecutive 992-byte {@code MSFU} snapshots are skipped (default {@code true}). */
    public void setDeduplicateUniforms(boolean deduplicateUniforms) {
        synchronized (uniformLock) {
            this.deduplicateUniforms = deduplicateUniforms;
        }
    }

    public boolean isDeduplicateUniforms() {
        synchronized (uniformLock) {
            return deduplicateUniforms;
        }
    }

    /**
     * Controls whether {@link #pushUniforms} skips uploading {@code MSFU} snapshots whose
     * {@code gbufferProjection} is still the identity matrix (default {@code false} for
     * compatibility with callers transmitting default {@link ShaderFrameUniforms}). Zero and
     * non-finite G-buffer matrices are always skipped regardless of this flag.
     */
    public void setRequirePopulatedProjection(boolean requirePopulatedProjection) {
        synchronized (uniformLock) {
            this.requirePopulatedProjection = requirePopulatedProjection;
            if (!requirePopulatedProjection) {
                this.warnedIdentityProjection = false;
                this.warnedAutoPopulateFailed = false;
            }
        }
    }

    public boolean isRequirePopulatedProjection() {
        synchronized (uniformLock) {
            return requirePopulatedProjection;
        }
    }

    /** Installs an optional zero-copy {@link MsfuSink}, or {@code null} to use {@code setConfig} hex. */
    public void setMsfuSink(MsfuSink msfuSink) {
        synchronized (uniformLock) {
            if (this.msfuSink != msfuSink) {
                this.msfuSink = msfuSink;
                this.lastSentDestination = null;
                this.lastSentViaSink = false;
                this.uniformCacheRevision++;
            }
        }
    }

    /**
     * Installs an optional {@link LightingFlagsListener} invoked outside internal locks whenever
     * the effective lighting flags change, or {@code null} to clear. Preserved across
     * {@link #reset()}.
     */
    public void setLightingFlagsListener(LightingFlagsListener listener) {
        synchronized (stateLock) {
            this.lightingFlagsListener = listener;
        }
    }

    /**
     * Forces the next enabled {@link #pushUniforms} call to transmit even if bytes are unchanged.
     * Retains per-{@link ShaderFrameUniforms} auto-populated matrix tracking so disable/re-enable
     * or cache invalidation continues refreshing from {@code HostFrame} until the caller modifies
     * that instance's matrices or calls {@link #reset()}.
     */
    public void invalidateUniformCache() {
        synchronized (uniformLock) {
            invalidateUniformCacheLocked();
        }
    }

    private void invalidateUniformCacheLocked() {
        this.hasLastSentMsfu = false;
        this.lastSentDestination = null;
        this.lastSentViaSink = false;
        this.uniformCacheRevision++;
        this.warnedInvalidMatrix = false;
        this.warnedIdentityProjection = false;
        this.warnedAutoPopulateFailed = false;
    }

    /** Clears the cached shader state so the next {@link #syncShaderState} re-evaluates cleanly. */
    public void invalidateStateCache() {
        boolean enqueued;
        synchronized (stateLock) {
            enqueued = enqueueLightingLocked(invalidateStateCacheLocked()) != OUTCOME_NONE;
        }
        if (enqueued) {
            drainAfterCommit(null);
        }
    }

    private LightingDispatch invalidateStateCacheLocked() {
        int prevLighting = effectiveLightingMaskLocked();
        this.hasAppliedState = false;
        this.appliedState.clear();
        this.appliedFlags = 0;
        this.appliedDepthSnapshotFbo = 0;
        this.suppressVanillaClouds = false;
        this.appliedPipelineActive = false;
        this.pipelineState = PIPELINE_UNSET;
        this.forceStateReapply = false;
        this.stateGeneration++;
        return lightingDispatchLocked(prevLighting, 0);
    }

    private int effectiveLightingMaskLocked() {
        return (hasAppliedState && appliedState.enabled) ? (appliedFlags & FLAG_LIGHTING_MASK) : 0;
    }

    private LightingDispatch lightingDispatchLocked(int prevMask, int nextMask) {
        LightingFlagsListener listener = this.lightingFlagsListener;
        if (listener == null || prevMask == nextMask) {
            return null;
        }
        return new LightingDispatch(
                listener,
                (nextMask & FLAG_OLD_LIGHTING_DISABLED) != 0,
                (nextMask & FLAG_SEPARATE_AO) != 0);
    }

    /**
     * Invalidates both shader-state and {@code MSFU} uniform deduplication so the next
     * {@link #syncShaderState} re-applies active bindings (including recycled OpenGL FBO, texture,
     * or program IDs across a pack swap) and the next enabled {@link #pushUniforms} re-transmits
     * even if serialized bytes are unchanged.
     *
     * <p>Unlike {@link #reset()}, this retains the last applied state until the next sync (so a
     * swap directly to Off still emits a disable transition and cloud suppression does not flicker
     * before the next sync), preserves per-{@link ShaderFrameUniforms} auto-populated matrix
     * tracking, keeps allocated off-heap scratch bindings, and preserves configuration.
     */
    public void invalidateDeduplicationState() {
        synchronized (uniformLock) {
            invalidateUniformCacheLocked();
            synchronized (stateLock) {
                this.forceStateReapply = true;
                this.stateGeneration++;
            }
        }
    }

    /** Resets cached state, cached uniform snapshot, and off-heap scratch bindings (preserves config). */
    public void reset() {
        boolean enqueued;
        synchronized (uniformLock) {
            invalidateUniformCacheLocked();
            clearLastAutoPopulated();
            this.offHeapBackend = null;
            this.offHeapMsfu = null;
            this.offHeapQuery = null;
            synchronized (stateLock) {
                enqueued = enqueueLightingLocked(invalidateStateCacheLocked()) != OUTCOME_NONE;
            }
        }
        if (enqueued) {
            drainAfterCommit(null);
        }
    }

    /**
     * Synchronizes native shader state into {@code runtime} and, if shaders remain enabled,
     * uploads the latest 992-byte {@code MSFU} uniform snapshot.
     *
     * @return {@code true} if shader state changed or uniforms were transmitted.
     */
    public boolean syncFrame(HostCoreRuntime runtime) {
        if (runtime == null) {
            return false;
        }
        int sync = syncShaderState(runtime, true);
        if (sync == SYNC_APPLIED_PUSH_DEFERRED) {
            return true;
        }
        boolean pushed = pushUniforms(runtime);
        return sync != SYNC_NONE || pushed;
    }

    /**
     * Packs {@code runtime.gbufferBridge().getUniforms()} into the reusable 992-byte {@code MSFU}
     * buffers and transfers it to {@code runtime.backend()} only when enabled.
     *
     * <p>When {@code runtime.hostFrame()} is present and the bridge's uniforms are still
     * unpopulated (or unchanged from the previous auto-population of the same
     * {@link ShaderFrameUniforms} instance by this bridge), copies the current frame from
     * {@code HostFrame} via
     * {@link #populateUniformsFromHostFrame(OffHeapRegion, ShaderFrameUniforms)} before packing so
     * default identity matrices cannot overwrite valid native {@code HostFrame} transforms. When
     * {@link #isRequirePopulatedProjection()} is {@code true} and automatic population is selected
     * but fails, skips the upload while retaining the previous local uniforms (explicit
     * caller-supplied uniforms are unaffected). Callers should invoke this after capturing and
     * flushing the current frame's world matrices into {@code HostFrame}, before the first
     * consuming draw.
     */
    public boolean pushUniforms(HostCoreRuntime runtime) {
        return pushUniforms(runtime, false);
    }

    private boolean pushUniforms(HostCoreRuntime runtime, boolean invalidateBeforePush) {
        if (runtime == null) {
            return false;
        }
        boolean pushed = false;
        boolean needDrain = false;
        Throwable failure = null;
        try {
            synchronized (uniformLock) {
                try {
                    if (invalidateBeforePush) {
                        invalidateUniformCacheLocked();
                    }
                    ShaderGbufferBridge bridge = runtime.gbufferBridge();
                    NativeBackend backend = runtime.backend();
                    if (bridge == null || !bridge.isEnabled() || pipelineState == PIPELINE_INACTIVE) {
                        return false;
                    }
                    if (this.msfuSink == null && (backend == null || !backend.isBound())) {
                        return false;
                    }
                    OffHeapRegion hf = runtime.hostFrame();
                    ShaderFrameUniforms uniforms = bridge.getUniforms();
                    if (hf != null && shouldAutoPopulateFromHostFrame(uniforms)) {
                        if (populateUniformsFromHostFrame(hf, uniforms, hostFrameScratch)) {
                            recordLastAutoPopulated(uniforms);
                            warnedAutoPopulateFailed = false;
                        } else if (requirePopulatedProjection) {
                            uniformSkipCount++;
                            if (!warnedAutoPopulateFailed) {
                                warnedAutoPopulateFailed = true;
                                logWarn(diag, "SHADER_MSFU_HOST_FRAME_UNPOPULATED",
                                        "Skipped MSFU upload: HostFrame projection is missing or invalid while requirePopulatedProjection is enabled");
                            }
                            return false;
                        }
                    }
                    pushed = pushUniformsLocked(bridge, backend);
                } finally {
                    needDrain = dispatchPending;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                needDrain = false;
                throw (VirtualMachineError) t;
            }
            failure = t;
        } finally {
            drainPendingAfterUnlock(needDrain, failure);
        }
        if (failure != null) {
            rethrowUnchecked(failure);
        }
        return pushed;
    }

    static int mixIdentityHash(int h) {
        int x = h * 0x9E3779B9;
        return x ^ (x >>> 16);
    }

    private void pruneAutoPopulated() {
        Reference<? extends ShaderFrameUniforms> ref;
        while ((ref = this.autoPopulatedQueue.poll()) != null) {
            AutoPopulatedEntry target = (AutoPopulatedEntry) ref;
            AutoPopulatedEntry[] table = this.autoPopulatedTable;
            if (table == null || this.autoPopulatedCount == 0) {
                continue;
            }
            int mask = table.length - 1;
            int pos = mixIdentityHash(target.identityHash) & mask;
            while (true) {
                AutoPopulatedEntry cur = table[pos];
                if (cur == null) {
                    break;
                }
                if (cur == target) {
                    removeAutoPopulatedSlot(pos);
                    break;
                }
                pos = (pos + 1) & mask;
            }
        }
    }

    private int findAutoPopulatedSlot(ShaderFrameUniforms uniforms) {
        AutoPopulatedEntry[] table = this.autoPopulatedTable;
        if (table == null || this.autoPopulatedCount == 0) {
            return -1;
        }
        int mask = table.length - 1;
        int pos = mixIdentityHash(System.identityHashCode(uniforms)) & mask;
        while (true) {
            AutoPopulatedEntry cur = table[pos];
            if (cur == null) {
                return -1;
            }
            ShaderFrameUniforms owner = cur.get();
            if (owner == null) {
                removeAutoPopulatedSlot(pos);
                continue;
            }
            if (owner == uniforms) {
                return pos;
            }
            pos = (pos + 1) & mask;
        }
    }

    private void removeAutoPopulatedSlot(int slot) {
        AutoPopulatedEntry[] table = this.autoPopulatedTable;
        int mask = table.length - 1;
        int hole = slot;
        int next = (hole + 1) & mask;
        while (table[next] != null) {
            AutoPopulatedEntry candidate = table[next];
            int natural = mixIdentityHash(candidate.identityHash) & mask;
            if (((next - natural) & mask) >= ((next - hole) & mask)) {
                table[hole] = candidate;
                hole = next;
            }
            next = (next + 1) & mask;
        }
        table[hole] = null;
        this.autoPopulatedCount--;
    }

    private void rehashAutoPopulated(int newCapacity) {
        AutoPopulatedEntry[] oldTable = this.autoPopulatedTable;
        AutoPopulatedEntry[] nextTable = new AutoPopulatedEntry[newCapacity];
        int mask = newCapacity - 1;
        int kept = 0;
        if (oldTable != null) {
            for (int i = 0; i < oldTable.length; i++) {
                AutoPopulatedEntry entry = oldTable[i];
                if (entry == null || entry.get() == null) {
                    continue;
                }
                int pos = mixIdentityHash(entry.identityHash) & mask;
                while (nextTable[pos] != null) {
                    pos = (pos + 1) & mask;
                }
                nextTable[pos] = entry;
                kept++;
            }
        }
        this.autoPopulatedTable = nextTable;
        this.autoPopulatedCount = kept;
    }

    private void recordLastAutoPopulated(ShaderFrameUniforms uniforms) {
        pruneAutoPopulated();
        int existing = findAutoPopulatedSlot(uniforms);
        if (existing >= 0) {
            this.autoPopulatedTable[existing].snapshot(uniforms);
            return;
        }
        if (this.autoPopulatedTable == null) {
            this.autoPopulatedTable = new AutoPopulatedEntry[INITIAL_AUTO_POPULATED_CAPACITY];
        } else if ((this.autoPopulatedCount + 1) * 2 > this.autoPopulatedTable.length) {
            int nextCap = this.autoPopulatedTable.length << 1;
            if (nextCap <= 0) {
                throw new IllegalStateException("Auto-populated uniform table overflow");
            }
            rehashAutoPopulated(nextCap);
        }
        AutoPopulatedEntry entry = new AutoPopulatedEntry(uniforms, this.autoPopulatedQueue);
        entry.snapshot(uniforms);
        AutoPopulatedEntry[] table = this.autoPopulatedTable;
        int mask = table.length - 1;
        int pos = mixIdentityHash(entry.identityHash) & mask;
        while (table[pos] != null) {
            pos = (pos + 1) & mask;
        }
        table[pos] = entry;
        this.autoPopulatedCount++;
    }

    private void clearLastAutoPopulated() {
        AutoPopulatedEntry[] table = this.autoPopulatedTable;
        if (table != null) {
            for (int i = 0; i < table.length; i++) {
                AutoPopulatedEntry entry = table[i];
                if (entry != null) {
                    entry.clear();
                    table[i] = null;
                }
            }
            if (table.length > INITIAL_AUTO_POPULATED_CAPACITY) {
                this.autoPopulatedTable = null;
            }
            this.autoPopulatedCount = 0;
        }
        while (this.autoPopulatedQueue.poll() != null) {
            // Drain stale references enqueued before reset.
        }
    }

    int autoPopulatedCountForTest() {
        synchronized (uniformLock) {
            pruneAutoPopulated();
            return this.autoPopulatedCount;
        }
    }

    private boolean shouldAutoPopulateFromHostFrame(ShaderFrameUniforms uniforms) {
        if (uniforms == null) {
            return false;
        }
        pruneAutoPopulated();
        if (!hasPopulatedProjection(uniforms)) {
            return true;
        }
        int slot = findAutoPopulatedSlot(uniforms);
        if (slot < 0) {
            return false;
        }
        Runnable hook = this.afterAutoPopulateLookupForTest;
        if (hook != null) {
            hook.run();
        }
        AutoPopulatedEntry entry = this.autoPopulatedTable[slot];
        if (entry.matches(uniforms)) {
            return true;
        }
        // Tracked entry's matrices were explicitly updated; stop overriding from HostFrame.
        entry.clear();
        removeAutoPopulatedSlot(slot);
        return false;
    }

    /**
     * Packs {@code bridge.getUniforms()} into the reusable 992-byte {@code MSFU} buffers and
     * transfers it to {@link #setMsfuSink} (if configured) or {@code backend.setConfig} (hex).
     *
     * <p>Immediately returns {@code false} without serializing when {@code bridge == null} or
     * {@code !bridge.isEnabled()}. Rejects all-zero or non-finite G-buffer matrices, and skips
     * identity {@code gbufferProjection} when {@link #isRequirePopulatedProjection()} is
     * {@code true}. When {@link #isDeduplicateUniforms()} is {@code true} and both the packed
     * bytes and the destination (active {@link MsfuSink} or bound {@link NativeBackend} by
     * identity) match the previous successfully transmitted packet, skips transmission with zero
     * heap allocation and returns {@code false}.
     *
     * @return {@code true} when a packet was transmitted and accepted.
     */
    public boolean pushUniforms(ShaderGbufferBridge bridge, NativeBackend backend) {
        boolean pushed = false;
        boolean needDrain = false;
        Throwable failure = null;
        try {
            synchronized (uniformLock) {
                try {
                    pushed = pushUniformsLocked(bridge, backend);
                } finally {
                    needDrain = dispatchPending;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                needDrain = false;
                throw (VirtualMachineError) t;
            }
            failure = t;
        } finally {
            drainPendingAfterUnlock(needDrain, failure);
        }
        if (failure != null) {
            rethrowUnchecked(failure);
        }
        return pushed;
    }

    private boolean pushUniformsLocked(ShaderGbufferBridge bridge, NativeBackend backend) {
        if (bridge == null || !bridge.isEnabled() || pipelineState == PIPELINE_INACTIVE) {
            return false;
        }
        MsfuSink sink = this.msfuSink;
        if (sink == null && (backend == null || !backend.isBound())) {
            return false;
        }

        ShaderFrameUniforms uniforms = bridge.getUniforms();
        if (uniforms == null
                || !isFiniteNonZeroMatrix(uniforms.gbufferProjection)
                || !isFiniteNonZeroMatrix(uniforms.gbufferModelView)) {
            uniformSkipCount++;
            if (!warnedInvalidMatrix) {
                warnedInvalidMatrix = true;
                logWarn(diag, "SHADER_MSFU_INVALID_MATRIX",
                        "Skipped MSFU upload: gbufferModelView or gbufferProjection is zero or non-finite");
            }
            return false;
        }
        warnedInvalidMatrix = false;
        if (requirePopulatedProjection && isIdentityMatrix(uniforms.gbufferProjection)) {
            uniformSkipCount++;
            if (!warnedIdentityProjection) {
                warnedIdentityProjection = true;
                logWarn(diag, "SHADER_MSFU_IDENTITY_PROJECTION",
                        "Skipped MSFU upload: gbufferProjection is identity while requirePopulatedProjection is enabled");
            }
            return false;
        }
        warnedIdentityProjection = false;

        if (uniformDispatchDepth > 0) {
            // Re-entrant dispatch is about to overwrite scratchMsfu while an outer callback is in
            // flight; drop any prior cached packet and advance the revision so the outer call
            // cannot publish overwritten bytes on return.
            hasLastSentMsfu = false;
            lastSentDestination = null;
            lastSentViaSink = false;
            uniformCacheRevision++;
        }
        uniforms.serializeToLittleEndian(scratchMsfu, 0);
        sanitizeSerializedCameraCoords(scratchMsfu, uniforms);
        final boolean viaSink = sink != null;
        final Object destination;
        if (viaSink) {
            destination = sink;
        } else {
            destination = backend;
        }
        if (deduplicateUniforms
                && hasLastSentMsfu
                && lastSentViaSink == viaSink
                && lastSentDestination != null
                && lastSentDestination.get() == destination
                && Arrays.equals(scratchMsfu, lastSentMsfu)) {
            uniformSkipCount++;
            return false;
        }

        directMsfu.clear();
        directMsfu.put(scratchMsfu, 0, MSFU_BYTES);
        directMsfu.flip();

        long offHeapAddr = 0L;
        if (backend != null && backend.isBound()) {
            ensureOffHeapBuffersLocked(backend);
            if (offHeapMsfu != null && offHeapMsfu.address() != 0L && offHeapMsfu.byteSize() >= MSFU_BYTES) {
                offHeapMsfu.putBytes(0L, scratchMsfu, 0, MSFU_BYTES);
                backend.releaseFence();
                offHeapAddr = offHeapMsfu.address();
            }
        }

        final long dispatchRevision = uniformCacheRevision;
        final String dispatchConfigKey = viaSink ? null : this.configKey;
        boolean accepted;
        uniformDispatchDepth++;
        try {
            if (sink != null) {
                try {
                    accepted = sink.writeMsfu(scratchMsfu, 0, MSFU_BYTES, directMsfu, offHeapAddr);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    uniformFailCount++;
                    logWarn(diag, "SHADER_MSFU_SINK_FAILED", "MSFU sink write failed: " + t);
                    return false;
                }
            } else {
                encodeHex(scratchMsfu, 0, MSFU_BYTES, hexChars, 0);
                int rc = backend.setConfig(0L, dispatchConfigKey, new String(hexChars));
                accepted = rc >= 0;
                if (!accepted) {
                    uniformFailCount++;
                    logWarn(diag, "SHADER_MSFU_SEND_FAILED",
                            "setConfig('" + dispatchConfigKey + "') rejected MSFU packet rc=" + rc);
                    return false;
                }
            }
        } finally {
            uniformDispatchDepth--;
        }

        if (accepted) {
            if (uniformCacheRevision == dispatchRevision) {
                System.arraycopy(scratchMsfu, 0, lastSentMsfu, 0, MSFU_BYTES);
                hasLastSentMsfu = true;
                if (lastSentDestination == null || lastSentDestination.get() != destination) {
                    lastSentDestination = new WeakReference<Object>(destination);
                }
                lastSentViaSink = viaSink;
            }
            uniformPushCount++;
        } else {
            uniformFailCount++;
        }
        return accepted;
    }

    /**
     * Queries {@link #queryKind()} from {@code runtime.backend()} and synchronizes
     * {@link HostCoreRuntime#setGbufferShaderPrograms} when shader state changes.
     *
     * @return {@code true} if {@code setGbufferShaderPrograms} was invoked.
     */
    public boolean syncShaderState(final HostCoreRuntime runtime) {
        return syncShaderState(runtime, false) != SYNC_NONE;
    }

    private int syncShaderState(final HostCoreRuntime runtime, boolean deferUniformPush) {
        if (runtime == null) {
            return SYNC_NONE;
        }
        int mainColorTex = 0;
        int mainDepthTex = 0;
        OffHeapRegion hf = runtime.hostFrame();
        if (hf != null && hf.address() != 0L) {
            mainColorTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_COLOR_TEX));
            mainDepthTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_DEPTH_TEX));
        }
        int depthSnapshotFbo = readDepthSnapshotFbo(hf);
        boolean fallbackEnabled = runtime.gbufferBridge().isEnabled();
        return syncFromBackend(
                runtime.backend(), runtime, null,
                mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled, deferUniformPush);
    }

    /**
     * Queries {@link #queryKind()} from {@code backend} using the reusable aligned off-heap buffer
     * and invokes {@code target} only when state changes.
     *
     * @return {@code true} if {@code target.apply} was invoked.
     */
    public boolean syncShaderState(
            NativeBackend backend, StateTarget target, int mainColorTex, int mainDepthTex) {
        Objects.requireNonNull(target, "target");
        return syncFromBackend(backend, null, target, mainColorTex, mainDepthTex, 0, false, false) != SYNC_NONE;
    }

    /**
     * Parses a pre-fetched {@link #QUERY_SHADER_STATE} byte array and applies changes to
     * {@code runtime.setGbufferShaderPrograms}. A {@code null} or empty array disables cleanly.
     */
    public boolean syncShaderState(byte[] rawResponse, final HostCoreRuntime runtime) {
        if (runtime == null) {
            return false;
        }
        int mainColorTex = 0;
        int mainDepthTex = 0;
        OffHeapRegion hf = runtime.hostFrame();
        if (hf != null && hf.address() != 0L) {
            mainColorTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_COLOR_TEX));
            mainDepthTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_DEPTH_TEX));
        }
        int depthSnapshotFbo = readDepthSnapshotFbo(hf);
        boolean fallbackEnabled = runtime.gbufferBridge().isEnabled();
        return applyRawBytes(rawResponse, rawResponse != null ? rawResponse.length : 0,
                runtime, null, mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled, false, 0L, false)
                != SYNC_NONE;
    }

    /**
     * Parses a pre-fetched {@link #QUERY_SHADER_STATE} byte array and applies changes to
     * {@code target}. A {@code null} or empty array disables cleanly.
     */
    public boolean syncShaderState(
            byte[] rawResponse, StateTarget target, int mainColorTex, int mainDepthTex) {
        Objects.requireNonNull(target, "target");
        return applyRawBytes(rawResponse, rawResponse != null ? rawResponse.length : 0,
                null, target, mainColorTex, mainDepthTex, 0, false, false, 0L, false) != SYNC_NONE;
    }

    private static int readDepthSnapshotFbo(OffHeapRegion hf) {
        if (hf != null && hf.address() != 0L && hf.byteSize() >= HostAbi.HF_DEPTHTEX1_FBO + 4L) {
            return Math.max(0, hf.getInt(HostAbi.HF_DEPTHTEX1_FBO));
        }
        return 0;
    }

    private int syncFromBackend(
            NativeBackend backend,
            HostCoreRuntime runtimeTarget,
            StateTarget callbackTarget,
            int mainColorTex,
            int mainDepthTex,
            int depthSnapshotFbo,
            boolean fallbackEnabled,
            boolean deferUniformPush) {
        if (Thread.holdsLock(uniformLock)) {
            // Avoid queryLock -> uniformLock inversion when a uniform sink or backend.setConfig
            // callback re-enters syncShaderState on the same thread.
            synchronized (stateLock) {
                forceStateReapply = true;
                stateGeneration++;
            }
            logWarn(diag, "SHADER_STATE_REENTRANT_SYNC",
                    "Skipped re-entrant backend syncShaderState while uniformLock is held; deferred to next sync");
            return SYNC_NONE;
        }
        if (backend == null || !backend.isBound()) {
            return finishOutcome(
                    commitDisabled(fallbackEnabled, false, 0L, runtimeTarget, callbackTarget),
                    false);
        }
        long qk = this.queryKind;
        boolean usedOffHeap = false;
        long badLength = -1L;
        StateDispatch outcome = OUTCOME_NONE;
        boolean needDrain = false;
        Throwable queryFailure = null;
        try {
            synchronized (queryLock) {
                try {
                    OffHeapRegion queryBuf = ensureOffHeapQueryBuffer(backend);
                    if (queryBuf != null && queryBuf.address() != 0L
                            && queryBuf.byteSize() >= HostAbi.SHADER_STATE_WIRE_BYTES) {
                        usedOffHeap = true;
                        long startGen;
                        synchronized (stateLock) {
                            stateQueryCount++;
                            startGen = stateGeneration;
                        }
                        long got = backend.query(qk, 0L, queryBuf.address(), HostAbi.SHADER_STATE_WIRE_BYTES);
                        if (got <= 0L) {
                            outcome = commitDisabled(
                                    fallbackEnabled, true, startGen, runtimeTarget, callbackTarget);
                        } else if (got != HostAbi.SHADER_STATE_WIRE_BYTES) {
                            badLength = got;
                            outcome = commitDisabled(
                                    fallbackEnabled, true, startGen, runtimeTarget, callbackTarget);
                        } else {
                            backend.acquireFence();
                            queryBuf.getBytes(0L, scratchQuery, 0, HostAbi.SHADER_STATE_WIRE_BYTES);
                            outcome = commitParsedSlice(
                                    scratchQuery, 0, HostAbi.SHADER_STATE_WIRE_BYTES,
                                    runtimeTarget, callbackTarget, mainColorTex, mainDepthTex,
                                    depthSnapshotFbo, fallbackEnabled, true, startGen, deferUniformPush);
                        }
                    }
                } finally {
                    needDrain = dispatchPending;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                needDrain = false;
                throw (VirtualMachineError) t;
            }
            queryFailure = t;
        } finally {
            if (queryFailure != null) {
                drainPendingAfterUnlock(needDrain, queryFailure);
            }
        }
        if (queryFailure != null) {
            rethrowUnchecked(queryFailure);
        }
        if (badLength > 0L) {
            logWarn(diag, "SHADER_STATE_BAD_LENGTH",
                    "QUERY_SHADER_STATE returned " + badLength + " bytes (expected "
                            + HostAbi.SHADER_STATE_WIRE_BYTES + ")");
        }
        if (usedOffHeap) {
            return finishOutcome(outcome, needDrain);
        }
        if (needDrain) {
            drainDispatches(null);
        }
        if (runtimeTarget != null) {
            long startGen;
            synchronized (stateLock) {
                stateQueryCount++;
                startGen = stateGeneration;
            }
            byte[] raw = runtimeTarget.queryBytes(qk, 0L);
            return applyRawBytes(raw, raw != null ? raw.length : 0,
                    runtimeTarget, callbackTarget, mainColorTex, mainDepthTex, depthSnapshotFbo,
                    fallbackEnabled, true, startGen, deferUniformPush);
        }
        return finishOutcome(
                commitDisabled(fallbackEnabled, false, 0L, runtimeTarget, callbackTarget),
                false);
    }

    private int applyRawBytes(
            byte[] raw,
            int length,
            HostCoreRuntime runtimeTarget,
            StateTarget callbackTarget,
            int mainColorTex,
            int mainDepthTex,
            int depthSnapshotFbo,
            boolean fallbackEnabled,
            boolean checkStartGen,
            long startGen,
            boolean deferUniformPush) {
        if (raw == null || length <= 0) {
            return finishOutcome(
                    commitDisabled(fallbackEnabled, checkStartGen, startGen, runtimeTarget, callbackTarget),
                    false);
        }
        if (length != HostAbi.SHADER_STATE_WIRE_BYTES) {
            logWarn(diag, "SHADER_STATE_BAD_LENGTH",
                    "QUERY_SHADER_STATE payload length " + length + " (expected "
                            + HostAbi.SHADER_STATE_WIRE_BYTES + ")");
            return finishOutcome(
                    commitDisabled(fallbackEnabled, checkStartGen, startGen, runtimeTarget, callbackTarget),
                    false);
        }
        StateDispatch outcome = commitParsedSlice(
                raw, 0, length, runtimeTarget, callbackTarget, mainColorTex, mainDepthTex,
                depthSnapshotFbo, fallbackEnabled, checkStartGen, startGen, deferUniformPush);
        return finishOutcome(outcome, false);
    }

    private int finishOutcome(StateDispatch outcome, boolean forceDrainCheck) {
        boolean applied = outcome != OUTCOME_NONE && outcome != OUTCOME_LIGHTING;
        StateDispatch callerPushNode = (applied && outcome != OUTCOME_APPLIED) ? outcome : null;
        boolean drainedCallerPush = false;
        if (outcome != OUTCOME_NONE) {
            drainedCallerPush = drainAfterCommit(callerPushNode);
        } else if (forceDrainCheck || dispatchPending) {
            drainDispatches(null);
        }
        if (!applied) {
            return SYNC_NONE;
        }
        return (callerPushNode != null && !drainedCallerPush)
                ? SYNC_APPLIED_PUSH_DEFERRED
                : SYNC_APPLIED;
    }

    private boolean drainAfterCommit(StateDispatch callerPushNode) {
        Runnable hook = this.beforeDrainDispatchesForTest;
        if (hook != null
                && !Thread.holdsLock(queryLock)
                && !Thread.holdsLock(uniformLock)
                && !Thread.holdsLock(stateLock)) {
            hook.run();
        }
        return drainDispatches(callerPushNode);
    }

    private void drainPendingAfterUnlock(boolean needDrain, Throwable primary) {
        if (!needDrain) {
            return;
        }
        if (primary == null) {
            drainDispatches(null);
            return;
        }
        try {
            drainDispatches(null);
        } catch (Throwable secondary) {
            addSuppressedSafely(primary, secondary);
        }
    }

    private void enqueueDispatchLocked(StateDispatch node) {
        if (dispatchTail == null) {
            dispatchHead = node;
            dispatchTail = node;
        } else {
            dispatchTail.next = node;
            dispatchTail = node;
        }
        dispatchPending = true;
    }

    private StateDispatch enqueueLightingLocked(LightingDispatch lighting) {
        if (lighting == null) {
            return OUTCOME_NONE;
        }
        enqueueDispatchLocked(StateDispatch.lightingOnly(lighting));
        return OUTCOME_LIGHTING;
    }

    private boolean drainDispatches(StateDispatch callerPushNode) {
        if (Thread.holdsLock(queryLock) || Thread.holdsLock(uniformLock) || Thread.holdsLock(stateLock)) {
            return false;
        }
        synchronized (stateLock) {
            if (dispatchDraining || dispatchHead == null) {
                return false;
            }
            dispatchDraining = true;
        }
        boolean finishedNormally = false;
        boolean drainedCallerPush = false;
        try {
            while (true) {
                StateDispatch next;
                synchronized (stateLock) {
                    next = dispatchHead;
                    if (next == null) {
                        dispatchPending = false;
                        dispatchDraining = false;
                        finishedNormally = true;
                        return drainedCallerPush;
                    }
                    dispatchHead = next.next;
                    if (dispatchHead == null) {
                        dispatchTail = null;
                    }
                    next.next = null;
                }
                boolean isCallerPush = callerPushNode != null && next == callerPushNode;
                Throwable failure = null;
                if (next.hasStateApply) {
                    try {
                        next.apply();
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        failure = t;
                    }
                }
                boolean willPushUniforms = !isCallerPush
                        && failure == null
                        && next.pushUniformsAfterApply
                        && next.runtime != null;
                if (isCallerPush) {
                    drainedCallerPush = true;
                }
                if (willPushUniforms) {
                    try {
                        // Invalidate again right before pushing when bindings changed so an earlier
                        // deferred push in the same drain cannot hide this node behind dedup cache.
                        pushUniforms(next.runtime, next.bindingsChanged);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        failure = t;
                    }
                } else if (failure == null && next.hasStateApply && next.bindingsChanged) {
                    invalidateUniformCache();
                }
                if (next.lighting != null) {
                    if (failure != null) {
                        try {
                            next.lighting.notifyListener();
                        } catch (Throwable secondary) {
                            addSuppressedSafely(failure, secondary);
                        }
                    } else {
                        next.lighting.notifyListener();
                    }
                }
                if (failure != null) {
                    rethrowUnchecked(failure);
                }
            }
        } finally {
            if (!finishedNormally) {
                synchronized (stateLock) {
                    dispatchDraining = false;
                    dispatchPending = dispatchHead != null;
                }
            }
        }
    }

    private StateDispatch commitParsedSlice(
            byte[] raw,
            int offset,
            int length,
            HostCoreRuntime runtimeTarget,
            StateTarget callbackTarget,
            int mainColorTex,
            int mainDepthTex,
            int depthSnapshotFbo,
            boolean fallbackEnabled,
            boolean checkStartGen,
            long startGen,
            boolean deferUniformPush) {
        // Steady-state fast path acquires only the leaf stateLock (no uniformLock contention).
        synchronized (stateLock) {
            boolean raced = checkStartGen && stateGeneration != startGen;
            if (!ShaderState.parseInto(raw, offset, length, parsedState) || !parsedState.enabled) {
                if (!((hasAppliedState && appliedPipelineActive) || fallbackEnabled)) {
                    return enqueueLightingLocked(commitDisabledLocked(raced));
                }
            } else {
                int rawFlags = parsedState.flags & 0xFF;
                boolean wantShadow = (rawFlags & FLAG_SHADOW) != 0 && parsedState.shadowFbo > 0;
                boolean wantGbuffers = (rawFlags & FLAG_GBUFFERS) != 0 && parsedState.gbufferFbo > 0;
                boolean wantDepthSnapshot = (rawFlags & FLAG_DEPTH_SNAPSHOT) != 0;
                if (!wantShadow && !wantGbuffers) {
                    if (!((hasAppliedState && appliedPipelineActive) || fallbackEnabled)) {
                        return enqueueLightingLocked(commitCompositeOnlyInactiveLocked(rawFlags, raced));
                    }
                } else {
                    int resolvedDepthSnapshotFbo = wantDepthSnapshot ? Math.max(0, depthSnapshotFbo) : 0;
                    if (!forceStateReapply && !raced
                            && hasAppliedState && appliedPipelineActive && appliedState.enabled
                            && appliedState.sameAs(parsedState)
                            && appliedDepthSnapshotFbo == resolvedDepthSnapshotFbo) {
                        return OUTCOME_NONE;
                    }
                }
            }
        }

        // Transition path: acquire uniformLock -> stateLock so pipelineState updates and
        // MSFU uniform cache invalidation are atomic with respect to pushUniforms, and enqueue
        // the dispatch node under the same stateLock hold to preserve commit order.
        synchronized (uniformLock) {
            synchronized (stateLock) {
                boolean raced = checkStartGen && stateGeneration != startGen;
                if (!ShaderState.parseInto(raw, offset, length, parsedState) || !parsedState.enabled) {
                    boolean currentlyEnabled = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
                    LightingDispatch lighting = commitDisabledLocked(raced);
                    if (!currentlyEnabled) {
                        return enqueueLightingLocked(lighting);
                    }
                    invalidateUniformCacheLocked();
                    stateApplyCount++;
                    enqueueDispatchLocked(StateDispatch.disable(runtimeTarget, callbackTarget, lighting));
                    return OUTCOME_APPLIED;
                }
                int rawFlags = parsedState.flags & 0xFF;
                boolean nextSuppressClouds = (rawFlags & FLAG_SUPPRESS_CLOUDS) != 0;
                boolean wantShadow = (rawFlags & FLAG_SHADOW) != 0 && parsedState.shadowFbo > 0;
                boolean wantGbuffers = (rawFlags & FLAG_GBUFFERS) != 0 && parsedState.gbufferFbo > 0;
                boolean wantDepthSnapshot = (rawFlags & FLAG_DEPTH_SNAPSHOT) != 0;
                if (!wantShadow && !wantGbuffers) {
                    // Composite-only or unallocated geometry pipeline: retain suppressVanillaClouds
                    // and appliedFlags while disabling ShaderGbufferBridge overrides and MSFU uploads.
                    boolean wasPipeline = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
                    LightingDispatch lighting = commitCompositeOnlyInactiveLocked(rawFlags, raced);
                    if (!wasPipeline) {
                        return enqueueLightingLocked(lighting);
                    }
                    invalidateUniformCacheLocked();
                    stateApplyCount++;
                    enqueueDispatchLocked(StateDispatch.disable(runtimeTarget, callbackTarget, lighting));
                    return OUTCOME_APPLIED;
                }
                int resolvedDepthSnapshotFbo = wantDepthSnapshot ? Math.max(0, depthSnapshotFbo) : 0;
                if (!forceStateReapply && !raced
                        && hasAppliedState && appliedPipelineActive && appliedState.enabled
                        && appliedState.sameAs(parsedState)
                        && appliedDepthSnapshotFbo == resolvedDepthSnapshotFbo) {
                    return OUTCOME_NONE;
                }
                int prevLighting = effectiveLightingMaskLocked();
                boolean wasPipeline = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
                boolean bindingsChanged = !wasPipeline
                        || !hasAppliedState
                        || forceStateReapply
                        || raced
                        || appliedState.gbufferFbo != parsedState.gbufferFbo
                        || appliedState.shadowFbo != parsedState.shadowFbo
                        || appliedState.shadowRes != parsedState.shadowRes
                        || appliedState.depthTex1 != parsedState.depthTex1
                        || ((appliedFlags ^ rawFlags)
                                & (FLAG_SHADOW | FLAG_GBUFFERS | FLAG_DEPTH_SNAPSHOT | FLAG_LIGHTING_MASK)) != 0
                        || !Arrays.equals(appliedState.stagePrograms, parsedState.stagePrograms);
                if (bindingsChanged) {
                    // Re-enabling, swapping packs/bindings, changing lighting flags, or forcing
                    // re-apply must re-upload the MSFU packet even if serialized uniforms match.
                    invalidateUniformCacheLocked();
                }
                appliedState.copyFrom(parsedState);
                appliedFlags = rawFlags;
                suppressVanillaClouds = nextSuppressClouds;
                appliedPipelineActive = true;
                pipelineState = PIPELINE_ACTIVE;
                appliedDepthSnapshotFbo = resolvedDepthSnapshotFbo;
                hasAppliedState = true;
                forceStateReapply = raced;
                stateApplyCount++;
                LightingDispatch lighting = lightingDispatchLocked(prevLighting, rawFlags & FLAG_LIGHTING_MASK);
                boolean pushAfterApply = deferUniformPush && runtimeTarget != null;
                StateDispatch node = new StateDispatch(
                        true,
                        true,
                        filterStagePrograms(appliedState, wantShadow, wantGbuffers),
                        wantGbuffers ? appliedState.gbufferFbo : 0,
                        wantShadow ? appliedState.shadowFbo : 0,
                        appliedState.shadowRes,
                        wantDepthSnapshot ? appliedState.depthTex1 : 0,
                        resolvedDepthSnapshotFbo,
                        runtimeTarget,
                        callbackTarget,
                        mainColorTex,
                        mainDepthTex,
                        lighting,
                        pushAfterApply,
                        bindingsChanged);
                enqueueDispatchLocked(node);
                return pushAfterApply ? node : OUTCOME_APPLIED;
            }
        }
    }

    private StateDispatch commitDisabled(
            boolean fallbackEnabled,
            boolean checkStartGen,
            long startGen,
            HostCoreRuntime runtimeTarget,
            StateTarget callbackTarget) {
        synchronized (stateLock) {
            if (!((hasAppliedState && appliedPipelineActive) || fallbackEnabled)) {
                return enqueueLightingLocked(
                        commitDisabledLocked(checkStartGen && stateGeneration != startGen));
            }
        }
        synchronized (uniformLock) {
            synchronized (stateLock) {
                boolean currentlyEnabled = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
                LightingDispatch lighting = commitDisabledLocked(checkStartGen && stateGeneration != startGen);
                if (!currentlyEnabled) {
                    return enqueueLightingLocked(lighting);
                }
                invalidateUniformCacheLocked();
                stateApplyCount++;
                enqueueDispatchLocked(StateDispatch.disable(runtimeTarget, callbackTarget, lighting));
                return OUTCOME_APPLIED;
            }
        }
    }

    private LightingDispatch commitDisabledLocked(boolean raced) {
        int prevLighting = effectiveLightingMaskLocked();
        appliedState.clear();
        appliedFlags = 0;
        appliedDepthSnapshotFbo = 0;
        suppressVanillaClouds = false;
        appliedPipelineActive = false;
        pipelineState = PIPELINE_INACTIVE;
        hasAppliedState = true;
        forceStateReapply = raced;
        return lightingDispatchLocked(prevLighting, 0);
    }

    private LightingDispatch commitCompositeOnlyInactiveLocked(int rawFlags, boolean raced) {
        int prevLighting = effectiveLightingMaskLocked();
        appliedState.copyFrom(parsedState);
        appliedFlags = rawFlags;
        suppressVanillaClouds = (rawFlags & FLAG_SUPPRESS_CLOUDS) != 0;
        appliedPipelineActive = false;
        pipelineState = PIPELINE_INACTIVE;
        appliedDepthSnapshotFbo = 0;
        hasAppliedState = true;
        forceStateReapply = raced;
        return lightingDispatchLocked(prevLighting, rawFlags & FLAG_LIGHTING_MASK);
    }

    private static int[] filterStagePrograms(ShaderState state, boolean wantShadow, boolean wantGbuffers) {
        int[] filtered = new int[SHADER_STATE_STAGE_COUNT];
        for (int i = 0; i < SHADER_STATE_STAGE_COUNT; i++) {
            int prog = state.stagePrograms[i];
            if (prog <= 0) {
                continue;
            }
            if ((wantShadow && ShaderGbufferBridge.isShadowStage(i))
                    || (wantGbuffers && ShaderGbufferBridge.isGbufferStage(i))) {
                filtered[i] = prog;
            }
        }
        return filtered;
    }

    private OffHeapRegion ensureOffHeapQueryBuffer(NativeBackend backend) {
        synchronized (uniformLock) {
            ensureOffHeapBuffersLocked(backend);
            return offHeapQuery;
        }
    }

    private void ensureOffHeapBuffersLocked(NativeBackend backend) {
        if (offHeapBackend == backend) {
            return;
        }
        offHeapBackend = backend;
        offHeapMsfu = null;
        offHeapQuery = null;
        try {
            offHeapMsfu = backend.allocAligned(MSFU_BYTES, HostAbi.ALIGNMENT);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "SHADER_MSFU_ALLOC_FAILED", "Off-heap MSFU buffer allocation failed: " + t);
        }
        try {
            offHeapQuery = backend.allocAligned(SHADER_STATE_BYTES, HostAbi.ALIGNMENT);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "SHADER_STATE_ALLOC_FAILED", "Off-heap query buffer allocation failed: " + t);
        }
    }

    // -----------------------------------------------------------------------
    // Inspection & counters
    // -----------------------------------------------------------------------

    public long uniformPushCount() {
        synchronized (uniformLock) {
            return uniformPushCount;
        }
    }

    public long uniformSkipCount() {
        synchronized (uniformLock) {
            return uniformSkipCount;
        }
    }

    public long uniformFailCount() {
        synchronized (uniformLock) {
            return uniformFailCount;
        }
    }

    public long stateQueryCount() {
        synchronized (stateLock) {
            return stateQueryCount;
        }
    }

    public long stateApplyCount() {
        synchronized (stateLock) {
            return stateApplyCount;
        }
    }

    public boolean hasAppliedState() {
        return hasAppliedState;
    }

    public boolean isShaderEnabled() {
        synchronized (stateLock) {
            return hasAppliedState && appliedState.enabled;
        }
    }

    /** Returns the applied {@code ShaderStateWire.flags} byte, or {@code 0} when disabled or invalid. */
    public int appliedFlags() {
        synchronized (stateLock) {
            return (hasAppliedState && appliedState.enabled) ? appliedFlags : 0;
        }
    }

    /**
     * Returns the last applied {@code ShaderStateWire.shadow_res} ({@code 0..65535}) parsed from
     * {@link #OFF_SHADOW_RES}, or {@code 0} when disabled or not yet applied.
     */
    public int shadowMapResolution() {
        synchronized (stateLock) {
            return (hasAppliedState && appliedState.enabled) ? appliedState.shadowRes : 0;
        }
    }

    /**
     * Returns the sun and moon orbit tilt angle in degrees ({@code sunPathRotation}).
     *
     * <p>The fixed {@value #SHADER_STATE_BYTES}-byte {@link #QUERY_SHADER_STATE} wire payload
     * ({@code ShaderStateWire}) does not currently carry {@code sunPathRotation} (it remains
     * internal to {@code packages/engine/gpu/shader_pass_runner.blood}), so this returns {@code 0.0f} until
     * an additive wire query or extended header exposes it.
     */
    public float sunPathRotationDeg() {
        return 0.0f;
    }

    /**
     * Returns {@code true} when shaders are enabled and {@link #FLAG_SUPPRESS_CLOUDS} is set,
     * including in composite-only mode when neither shadow nor gbuffers is active.
     */
    public boolean isSuppressVanillaClouds() {
        return suppressVanillaClouds;
    }

    /** Alias for {@link #isSuppressVanillaClouds()}. */
    public boolean shouldSuppressVanillaClouds() {
        return suppressVanillaClouds;
    }

    /**
     * Returns {@code true} when shaders are enabled and {@link #FLAG_OLD_LIGHTING_DISABLED} (bit 4)
     * is set in {@code ShaderStateWire.flags} (including in composite-only mode), or {@code false}
     * when disabled or not yet applied.
     */
    public boolean isOldLightingDisabled() {
        synchronized (stateLock) {
            return hasAppliedState && appliedState.enabled
                    && (appliedFlags & FLAG_OLD_LIGHTING_DISABLED) != 0;
        }
    }

    /**
     * Returns {@code true} when shaders are enabled and {@link #FLAG_SEPARATE_AO} (bit 5) is set in
     * {@code ShaderStateWire.flags} (including in composite-only mode), or {@code false} when
     * disabled or not yet applied.
     */
    public boolean isSeparateAoEnabled() {
        synchronized (stateLock) {
            return hasAppliedState && appliedState.enabled
                    && (appliedFlags & FLAG_SEPARATE_AO) != 0;
        }
    }

    /** Returns {@code true} when shaders are enabled, {@link #FLAG_SHADOW} is set, and {@code shadowFbo > 0}. */
    public boolean isShadowPassActive() {
        synchronized (stateLock) {
            return appliedPipelineActive
                    && (appliedFlags & FLAG_SHADOW) != 0
                    && appliedState.shadowFbo > 0;
        }
    }

    /** Alias for {@link #isShadowPassActive()}. */
    public boolean isShadowActive() {
        return isShadowPassActive();
    }

    /** Returns {@code true} when shaders are enabled, {@link #FLAG_GBUFFERS} is set, and {@code gbufferFbo > 0}. */
    public boolean isGbuffersActive() {
        synchronized (stateLock) {
            return appliedPipelineActive
                    && (appliedFlags & FLAG_GBUFFERS) != 0
                    && appliedState.gbufferFbo > 0;
        }
    }

    /** Alias for {@link #isGbuffersActive()}. */
    public boolean isGbufferActive() {
        return isGbuffersActive();
    }

    /** Copies the last applied shader state into {@code dst}; returns {@code false} if none yet. */
    public boolean lastState(ShaderState dst) {
        Objects.requireNonNull(dst, "dst");
        synchronized (stateLock) {
            if (!hasAppliedState) {
                dst.clear();
                return false;
            }
            dst.copyFrom(appliedState);
            return true;
        }
    }

    /** Returns a read-only view of the reusable 992-byte direct {@code MSFU} buffer. */
    public ByteBuffer directMsfuBuffer() {
        synchronized (uniformLock) {
            return directMsfu.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    /** Copies the most recently accepted 992-byte {@code MSFU} packet into {@code dst}. */
    public boolean copyLastMsfu(byte[] dst, int offset) {
        if (dst == null || offset < 0 || dst.length - offset < MSFU_BYTES) {
            throw new IllegalArgumentException(
                    "dst must have at least " + MSFU_BYTES + " bytes from offset " + offset);
        }
        synchronized (uniformLock) {
            if (!hasLastSentMsfu) {
                return false;
            }
            System.arraycopy(lastSentMsfu, 0, dst, offset, MSFU_BYTES);
            return true;
        }
    }

    // -----------------------------------------------------------------------
    // HostFrame -> ShaderFrameUniforms synchronization helpers
    // -----------------------------------------------------------------------

    /**
     * Returns {@code true} when {@code uniforms} carries a finite, non-zero, non-identity
     * {@code gbufferProjection} matrix (using the same {@code 1e-5} identity tolerance as
     * {@code pr_is_identity_mat4} in {@code packages/engine/gpu/shader_pass_runner.blood}).
     */
    public static boolean hasPopulatedProjection(ShaderFrameUniforms uniforms) {
        return uniforms != null
                && isFiniteNonZeroMatrix(uniforms.gbufferProjection)
                && !isIdentityMatrix(uniforms.gbufferProjection);
    }

    /**
     * Returns {@code true} when {@code uniforms} has a populated non-identity projection and a
     * finite, non-zero {@code gbufferModelView} matrix (identity model-view is permitted for a
     * level forward camera).
     */
    public static boolean hasPopulatedMatrices(ShaderFrameUniforms uniforms) {
        return hasPopulatedProjection(uniforms)
                && isFiniteNonZeroMatrix(uniforms.gbufferModelView);
    }

    /**
     * Returns {@code true} when {@code hostFrame} covers {@link HostAbi#HF_GBUFFER_PROJ} and holds
     * a finite, non-zero, non-identity, invertible 4x4 projection matrix. Performs zero heap
     * allocations in steady state.
     */
    public static boolean hasValidHostFrameProjection(OffHeapRegion hostFrame) {
        if (hostFrame == null || hostFrame.byteSize() < MIN_HOST_FRAME_UNIFORM_BYTES) {
            return false;
        }
        HostFrameScratch s = STATIC_HOST_FRAME_SCRATCH.get();
        readMat4(hostFrame, HostAbi.HF_GBUFFER_PROJ, s.proj);
        return isFiniteNonZeroMatrix(s.proj)
                && !isIdentityMatrix(s.proj)
                && ShaderGbufferBridge.invert4x4(s.proj, s.inv, s.invert32);
    }

    /**
     * Copies the active camera matrices, clip/fog distances, viewport, double-precision camera
     * positions, world time, celestial vectors, timing counters, weather, eye brightness, and held
     * light from a little-endian {@code HostFrame} region into {@code dst}, matching
     * {@code build_iris_uniforms_from_frame} in {@code packages/engine/gpu/shader_pass_runner.blood}.
     *
     * <p>Fail-closed: returns {@code false} without mutating {@code dst} if {@code hostFrame} or
     * {@code dst} is {@code null}, if {@code hostFrame} is shorter than
     * {@link #MIN_HOST_FRAME_UNIFORM_BYTES}, or if {@link HostAbi#HF_GBUFFER_PROJ} is zero,
     * non-finite, identity, or singular. Leaves shadow matrices untouched. Performs zero heap
     * allocations in steady state.
     *
     * @return {@code true} when {@code hostFrame} held a valid projection and {@code dst} was updated.
     */
    public static boolean populateUniformsFromHostFrame(
            OffHeapRegion hostFrame, ShaderFrameUniforms dst) {
        return populateUniformsFromHostFrame(hostFrame, dst, STATIC_HOST_FRAME_SCRATCH.get());
    }

    private static boolean populateUniformsFromHostFrame(
            OffHeapRegion hf, ShaderFrameUniforms dst, HostFrameScratch s) {
        if (hf == null || dst == null) {
            return false;
        }
        long byteSize = hf.byteSize();
        if (byteSize < MIN_HOST_FRAME_UNIFORM_BYTES) {
            return false;
        }
        readMat4(hf, HostAbi.HF_GBUFFER_PROJ, s.proj);
        if (!isFiniteNonZeroMatrix(s.proj) || isIdentityMatrix(s.proj)) {
            return false;
        }
        if (!ShaderGbufferBridge.invert4x4(s.proj, s.inv, s.invert32)) {
            return false;
        }

        int fbW = hf.getInt(HostAbi.HF_FB_WIDTH);
        int fbH = hf.getInt(HostAbi.HF_FB_HEIGHT);
        if (fbW > 0 && fbH > 0) {
            dst.setViewport((float) fbW, (float) fbH);
        }

        // Model-view matrix: identity is valid (level forward view); ignore zero, non-finite, or singular.
        readMat4(hf, HostAbi.HF_GBUFFER_MV, s.mv);
        if (isFiniteNonZeroMatrix(s.mv) && ShaderGbufferBridge.invert4x4(s.mv, s.inv, s.invert32)) {
            dst.setGbufferModelView(s.mv);
            if (byteSize >= HostAbi.HF_GBUFFER_MV_INV + 64L) {
                readMat4(hf, HostAbi.HF_GBUFFER_MV_INV, s.inv);
                if (isFiniteNonZeroMatrix(s.inv) && isApproxInverse(s.mv, s.inv)) {
                    System.arraycopy(s.inv, 0, dst.gbufferModelViewInverse, 0, 16);
                }
            }
        } else if (!isFiniteNonZeroMatrix(dst.gbufferModelView)) {
            ShaderGbufferBridge.setIdentity4x4(s.mv);
            dst.setGbufferModelView(s.mv);
        }

        // Projection matrix and inverse (prefer a consistent precomputed inverse when present).
        dst.setGbufferProjection(s.proj);
        if (byteSize >= HostAbi.HF_GBUFFER_PROJ_INV + 64L) {
            readMat4(hf, HostAbi.HF_GBUFFER_PROJ_INV, s.inv);
            if (isFiniteNonZeroMatrix(s.inv) && isApproxInverse(s.proj, s.inv)) {
                System.arraycopy(s.inv, 0, dst.gbufferProjectionInverse, 0, 16);
            }
        }

        // Clip planes and fog bounds matching build_iris_uniforms_from_frame.
        if (extractPerspectiveNearFar(s.proj, s.nearFar)) {
            dst.near = s.nearFar[0];
            dst.far = s.nearFar[1];
            dst.fogEnd = s.nearFar[1];
            dst.fogStart = s.nearFar[1] * 0.75f;
        } else {
            if (!Float.isFinite(dst.near) || dst.near <= 0.0f) {
                dst.near = RenderFrameSync.DEFAULT_DEPTH_NEAR;
            }
            float depthFar = hf.getFloat(HostAbi.HF_DEPTH_FAR);
            if (Float.isFinite(depthFar) && depthFar > dst.near && depthFar <= MAX_DEPTH_FAR) {
                dst.far = depthFar;
                dst.fogEnd = depthFar;
                dst.fogStart = depthFar * 0.75f;
            } else if (!Float.isFinite(dst.far) || dst.far <= dst.near) {
                float safeFar = Math.max(RenderFrameSync.DEFAULT_DEPTH_FAR, dst.near + 1.0f);
                dst.far = safeFar;
                dst.fogEnd = safeFar;
                dst.fogStart = safeFar * 0.75f;
            }
        }
        // Prefer OptiFine/Iris chunk render distance (stored in blocks, chunks * 16.0) when set.
        float renderDist = hf.getFloat(HostAbi.HF_RENDER_DISTANCE);
        if (Float.isFinite(renderDist) && renderDist > 0.0f
                && renderDist > dst.near && renderDist <= MAX_RENDER_DISTANCE_BLOCKS) {
            dst.far = renderDist;
            dst.fogEnd = renderDist;
            dst.fogStart = renderDist * 0.75f;
        }

        double camX = sanitizeCameraCoord(hf.getDouble(HostAbi.HF_CAM_POS), 0.0d);
        double camY = sanitizeCameraCoord(hf.getDouble(HostAbi.HF_CAM_POS + 8L), 0.0d);
        double camZ = sanitizeCameraCoord(hf.getDouble(HostAbi.HF_CAM_POS + 16L), 0.0d);
        dst.setCameraPosition(camX, camY, camZ);
        double prevX = sanitizeCameraCoord(hf.getDouble(HostAbi.HF_PREV_CAM_POS), dst.cameraPosition[0]);
        double prevY = sanitizeCameraCoord(hf.getDouble(HostAbi.HF_PREV_CAM_POS + 8L), dst.cameraPosition[1]);
        double prevZ = sanitizeCameraCoord(hf.getDouble(HostAbi.HF_PREV_CAM_POS + 16L), dst.cameraPosition[2]);
        dst.previousCameraPosition[0] = prevX;
        dst.previousCameraPosition[1] = prevY;
        dst.previousCameraPosition[2] = prevZ;

        long ticks = hf.getLong(HostAbi.HF_WORLD_TIME_TICKS);
        long dayRem = ((ticks % TICKS_PER_DAY) + TICKS_PER_DAY) % TICKS_PER_DAY;
        dst.worldTime = (int) dayRem;
        long dayNum = ticks >= 0L ? (ticks / TICKS_PER_DAY) : 0L;
        dst.worldDay = (int) (dayNum % 2147483647L);
        dst.moonPhase = (int) (dayNum % 8L);

        // HF_SUN_ANGLE_RAD uses vanilla radians (0 = noon, pi/2 = sunset, pi = midnight, 3pi/2 = sunrise).
        // Treat exact/near-zero as unset (matching packages/engine/gpu/shader_host.blood) and derive from worldTime.
        float sunRad = hf.getFloat(HostAbi.HF_SUN_ANGLE_RAD);
        float irisSunAngle;
        if (Float.isFinite(sunRad) && Math.abs(sunRad) > SUN_ANGLE_UNSET_EPS) {
            irisSunAngle = (float) (((double) sunRad / (2.0d * Math.PI)) + 0.25d);
        } else {
            irisSunAngle = (float) ((double) dayRem / (double) TICKS_PER_DAY);
        }
        dst.computeCelestialPositions(irisSunAngle, 0.0f);

        long rawFrameIdx = hf.getLong(HostAbi.HF_FRAME_INDEX);
        dst.frameCounter = (int) Long.remainderUnsigned(rawFrameIdx, 2147483647L);
        float dtSec = hf.getFloat(HostAbi.HF_DT_SEC);
        if (Float.isFinite(dtSec) && dtSec > 0.0f) {
            dst.frameTime = dtSec;
        }
        long timeNs = 0L;
        if (byteSize >= HostAbi.HF_VIRTUAL_TIME_NS + 8L) {
            timeNs = hf.getLong(HostAbi.HF_VIRTUAL_TIME_NS);
        }
        if (timeNs == 0L) {
            timeNs = hf.getLong(HostAbi.HF_WALL_TIME_NS);
        }
        if (timeNs != 0L) {
            double secs = unsignedLongToDouble(timeNs) * 1.0e-9d;
            double wrapped = secs - Math.floor(secs / FRAME_TIME_COUNTER_WRAP_SEC) * FRAME_TIME_COUNTER_WRAP_SEC;
            float ftc = (float) wrapped;
            dst.frameTimeCounter = (Float.isFinite(ftc) && ftc >= 0.0f
                    && ftc < (float) FRAME_TIME_COUNTER_WRAP_SEC) ? ftc : 0.0f;
        }

        float rain = clamp01(hf.getFloat(HostAbi.HF_RAIN_STRENGTH));
        dst.rainStrength = rain;
        dst.wetness = rain;
        dst.nightVision = clamp01(hf.getFloat(HostAbi.HF_NIGHT_VISION));
        int eyeWater = hf.getInt(HostAbi.HF_EYE_IN_WATER);
        dst.isEyeInWater = (eyeWater >= RenderFrameSync.EYE_IN_AIR
                && eyeWater <= RenderFrameSync.EYE_IN_POWDER_SNOW)
                ? eyeWater
                : RenderFrameSync.EYE_IN_AIR;
        dst.dimensionId = hf.getInt(HostAbi.HF_DIMENSION_ID);

        int blockLight = clampEyeLight(hf.getInt(HostAbi.HF_EYE_BLOCK_LIGHT));
        int skyLight = clampEyeLight(hf.getInt(HostAbi.HF_EYE_SKY_LIGHT));
        dst.eyeBrightness[0] = blockLight;
        dst.eyeBrightness[1] = skyLight;
        dst.eyeBrightnessSmooth[0] = blockLight;
        dst.eyeBrightnessSmooth[1] = skyLight;

        float heldLight = clamp01(hf.getFloat(HostAbi.HF_HELD_LIGHT));
        dst.heldBlockLightValue = Math.round(heldLight * 15.0f);
        return true;
    }

    private static void readMat4(OffHeapRegion hf, long baseOffset, float[] dst) {
        for (int i = 0; i < 16; i++) {
            dst[i] = hf.getFloat(baseOffset + (long) i * 4L);
        }
    }

    private static boolean isFiniteNonZeroMatrix(float[] m) {
        if (m == null || m.length < 16) {
            return false;
        }
        boolean anyNonZero = false;
        for (int i = 0; i < 16; i++) {
            float v = m[i];
            if (!Float.isFinite(v)) {
                return false;
            }
            if (v != 0.0f) {
                anyNonZero = true;
            }
        }
        return anyNonZero;
    }

    private static boolean isIdentityMatrix(float[] m) {
        if (m == null || m.length < 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            float v = m[i];
            if (!Float.isFinite(v)) {
                return false;
            }
            float expected = (i % 5 == 0) ? 1.0f : 0.0f;
            if (Math.abs(v - expected) > MATRIX_IDENTITY_EPS) {
                return false;
            }
        }
        return true;
    }

    private static boolean isApproxInverse(float[] a, float[] b) {
        for (int col = 0; col < 4; col++) {
            int bCol = col * 4;
            for (int row = 0; row < 4; row++) {
                double sum = 0.0d;
                for (int k = 0; k < 4; k++) {
                    sum += (double) a[k * 4 + row] * (double) b[bCol + k];
                }
                double expected = (row == col) ? 1.0d : 0.0d;
                if (!Double.isFinite(sum) || Math.abs(sum - expected) > MATRIX_INVERSE_TOL) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean extractPerspectiveNearFar(float[] proj, float[] outNearFar) {
        float m11 = proj[11];
        if (!Float.isFinite(m11) || Math.abs(m11 + 1.0f) > 0.01f) {
            return false;
        }
        float m10 = proj[10];
        float m14 = proj[14];
        float dn = m10 - 1.0f;
        float df = m10 + 1.0f;
        if (Math.abs(dn) < 1.0e-6f || Math.abs(df) < 1.0e-6f) {
            return false;
        }
        float nearP = m14 / dn;
        float farP = m14 / df;
        if (Float.isFinite(nearP) && Float.isFinite(farP)
                && nearP > 0.0f && farP > nearP && farP <= MAX_DEPTH_FAR) {
            outNearFar[0] = nearP;
            outNearFar[1] = farP;
            return true;
        }
        return false;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) {
            return 0.0f;
        }
        return v >= 1.0f ? 1.0f : v;
    }

    private static int clampEyeLight(int v) {
        if (v <= 0) {
            return 0;
        }
        return v >= MAX_EYE_LIGHT ? MAX_EYE_LIGHT : v;
    }

    private static boolean isFloatRepresentable(double v) {
        return Double.isFinite(v) && Float.isFinite((float) v);
    }

    private static double sanitizeCameraCoord(double v, double fallback) {
        return isFloatRepresentable(v) ? v : fallback;
    }

    private static void sanitizeSerializedCameraCoords(byte[] msfu, ShaderFrameUniforms uniforms) {
        int stdCamOff = ShaderFrameUniforms.OFF_STD_UBO + ShaderFrameUniforms.STD_OFF_CAMERA_POSITION;
        int stdPrevOff = ShaderFrameUniforms.OFF_STD_UBO + ShaderFrameUniforms.STD_OFF_PREV_CAMERA_POSITION;
        int stdEyeAltOff = ShaderFrameUniforms.OFF_STD_UBO + ShaderFrameUniforms.STD_OFF_EYE_ALTITUDE;
        int extCamOff = ShaderFrameUniforms.OFF_EXT_CAMERA_POS_F64;
        int extPrevOff = ShaderFrameUniforms.OFF_EXT_PREV_CAMERA_POS_F64;
        for (int i = 0; i < 3; i++) {
            double rawCur = uniforms.cameraPosition[i];
            double rawPrev = uniforms.previousCameraPosition[i];
            boolean curOk = isFloatRepresentable(rawCur);
            boolean prevOk = isFloatRepresentable(rawPrev);
            if (!curOk || !prevOk) {
                double safeCur = curOk ? rawCur : 0.0d;
                double safePrev = prevOk ? rawPrev : safeCur;
                if (!curOk) {
                    putFloatLe(msfu, stdCamOff + i * 4, (float) safeCur);
                    putDoubleLe(msfu, extCamOff + i * 8, safeCur);
                    if (i == 1) {
                        putFloatLe(msfu, stdEyeAltOff, (float) safeCur);
                    }
                }
                if (!prevOk) {
                    putFloatLe(msfu, stdPrevOff + i * 4, (float) safePrev);
                    putDoubleLe(msfu, extPrevOff + i * 8, safePrev);
                }
            }
        }
    }

    private static void putFloatLe(byte[] dst, int off, float value) {
        int bits = Float.floatToIntBits(value);
        dst[off] = (byte) bits;
        dst[off + 1] = (byte) (bits >>> 8);
        dst[off + 2] = (byte) (bits >>> 16);
        dst[off + 3] = (byte) (bits >>> 24);
    }

    private static void putDoubleLe(byte[] dst, int off, double value) {
        long bits = Double.doubleToLongBits(value);
        dst[off] = (byte) bits;
        dst[off + 1] = (byte) (bits >>> 8);
        dst[off + 2] = (byte) (bits >>> 16);
        dst[off + 3] = (byte) (bits >>> 24);
        dst[off + 4] = (byte) (bits >>> 32);
        dst[off + 5] = (byte) (bits >>> 40);
        dst[off + 6] = (byte) (bits >>> 48);
        dst[off + 7] = (byte) (bits >>> 56);
    }

    private static double unsignedLongToDouble(long v) {
        if (v >= 0L) {
            return (double) v;
        }
        return ((double) (v >>> 1)) * 2.0d + (double) (v & 1L);
    }

    // -----------------------------------------------------------------------
    // Hex helpers
    // -----------------------------------------------------------------------

    /** Encodes {@code src[srcOff .. srcOff + len)} as lowercase ASCII hex into {@code dst}. */
    public static void encodeHex(byte[] src, int srcOff, int len, char[] dst, int dstOff) {
        if (src == null || dst == null || srcOff < 0 || dstOff < 0 || len < 0
                || srcOff > src.length - len || dstOff > dst.length - len * 2) {
            throw new IllegalArgumentException("Hex encode slice out of bounds");
        }
        for (int i = 0; i < len; i++) {
            int b = src[srcOff + i] & 0xFF;
            dst[dstOff + i * 2] = HEX_LOWER[b >>> 4];
            dst[dstOff + i * 2 + 1] = HEX_LOWER[b & 0x0F];
        }
    }

    /** Encodes {@code src[srcOff .. srcOff + len)} as a lowercase hexadecimal {@link String}. */
    public static String toHex(byte[] src, int srcOff, int len) {
        char[] out = new char[len * 2];
        encodeHex(src, srcOff, len, out, 0);
        return new String(out);
    }

    /** Strictly decodes an even-length ASCII hexadecimal string into raw bytes. */
    public static byte[] decodeHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IllegalArgumentException("Hex string must be non-null with even length");
        }
        int n = hex.length() >>> 1;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            int hi = hexNibble(hex.charAt(i * 2));
            int lo = hexNibble(hex.charAt(i * 2 + 1));
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex digit at index " + (i * 2));
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static int hexNibble(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return 10 + (c - 'a');
        }
        if (c >= 'A' && c <= 'F') {
            return 10 + (c - 'A');
        }
        return -1;
    }

    private static void addSuppressedSafely(Throwable primary, Throwable secondary) {
        if (secondary instanceof VirtualMachineError) {
            throw (VirtualMachineError) secondary;
        }
        if (secondary != null && secondary != primary) {
            primary.addSuppressed(secondary);
        }
    }

    private static void rethrowUnchecked(Throwable t) {
        if (t instanceof RuntimeException) {
            throw (RuntimeException) t;
        }
        if (t instanceof Error) {
            throw (Error) t;
        }
        throw new RuntimeException(t);
    }

    private static void logWarn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }
}
