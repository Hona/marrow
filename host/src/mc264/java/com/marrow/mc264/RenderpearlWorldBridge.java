package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.RenderFrameSync;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.ShaderCompileException;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;

/**
 * Canonical, zero-reflection Minecraft {@code 26.4.1} world-render bridge backed by
 * {@code Renderpearl} and {@link RenderpearlMrhiReplayer}.
 *
 * <p>Provides one shared path for Vulkan (Windows/Linux), native Metal 3 (macOS), and OpenGL
 * with zero legacy GL calls. Reserved handles {@code 1..5} expose Minecraft's live main color
 * and depth views, a 256-byte {@code std140} frame UBO (128 B base + 128 B atmosphere), and default nearest/linear samplers
 * without exposing raw Java references or FBO IDs to Blood.
 */
public final class RenderpearlWorldBridge implements RenderpearlMrhiReplayer.ResourceTable, AutoCloseable {
    /** Matches {@code rhi.MRHI_HANDLE_MAIN_COLOR}. */
    public static final long HANDLE_MAIN_COLOR = 1L;
    /** Matches {@code rhi.MRHI_HANDLE_MAIN_DEPTH}. */
    public static final long HANDLE_MAIN_DEPTH = 2L;
    /** Matches {@code rhi.MRHI_HANDLE_FRAME_UBO}. */
    public static final long HANDLE_FRAME_UBO = 3L;
    /** Matches {@code rhi.MRHI_HANDLE_SAMPLER_NEAREST}. */
    public static final long HANDLE_SAMPLER_NEAREST = 4L;
    /** Matches {@code rhi.MRHI_HANDLE_SAMPLER_LINEAR}. */
    public static final long HANDLE_SAMPLER_LINEAR = 5L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_VFX_ALPHA}. */
    public static final long HANDLE_PIPE_VFX_ALPHA = 6L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_VFX_ADDITIVE}. */
    public static final long HANDLE_PIPE_VFX_ADDITIVE = 7L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_V32_OPAQUE}. */
    public static final long HANDLE_PIPE_V32_OPAQUE = 8L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_DECAL_ALPHA}. */
    public static final long HANDLE_PIPE_DECAL_ALPHA = 9L;
    /** Matches {@code rhi.MRHI_HANDLE_TEX_WHITE}. */
    public static final long HANDLE_TEX_WHITE = 10L;
    /** Matches {@code rhi.MRHI_HANDLE_DYN_VBO}. */
    public static final long HANDLE_DYN_VBO = 11L;
    /** Matches {@code rhi.MRHI_HANDLE_DYN_IBO}. */
    public static final long HANDLE_DYN_IBO = 12L;
    /** Matches {@code rhi.MRHI_HANDLE_LIGHTS_UBO}. */
    public static final long HANDLE_LIGHTS_UBO = 13L;
    /** Matches {@code rhi.MRHI_HANDLE_BONES_UBO}. */
    public static final long HANDLE_BONES_UBO = 14L;
    /** Matches {@code rhi.MRHI_HANDLE_SCENE_COLOR_COPY}. */
    public static final long HANDLE_SCENE_COLOR_COPY = 15L;
    /** Matches {@code rhi.MRHI_SUBMIT_FLAG_COPY_SCENE_COLOR}. */
    public static final int SUBMIT_FLAG_COPY_SCENE_COLOR = 1;
    /** Matches {@code rhi.MRHI_SUBMIT_FLAG_POST_GUI}. */
    public static final int SUBMIT_FLAG_POST_GUI = 2;
    /** {@code CMD_MRHI_SUBMIT} / {@code CMD_MRHI_RESOURCE} flag: 16-byte {@code (slot, offset, len, reserved=0)} arena descriptor. */
    public static final int SUBMIT_FLAG_ARENA = 4;
    /** Matches {@code rhi.MRHI_SUBMIT_FLAG_POST_GUI_OVERLAY} (replay after 3D UI previews). */
    public static final int SUBMIT_FLAG_POST_GUI_OVERLAY = 8;
    /** Byte size of an arena descriptor payload. */
    public static final int ARENA_DESC_BYTES = 16;
    /** Byte size of the shared-memory {@code MRHI} arena header (per-slab {@code u64 host_drained_count[3]} at offsets 0, 8, 16). */
    public static final int ARENA_HEADER_BYTES = 64;
    /** Per-slab size of the 3-frame shared-memory {@code MRHI} arena (4 MiB x 3 = 12 MiB). */
    public static final int ARENA_SLAB_BYTES = 4 * 1024 * 1024;
    private static final VarHandle ARENA_LONG_VH = ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN).varHandle();
    /** Native config key registering the 3-frame shared-memory {@code MRHI} arena. */
    public static final String CFG_MRHI_ARENA_REGION = "mrhi.arena_region";
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_UI48}. */
    public static final long HANDLE_PIPE_UI48 = 0x4000_0001L;
    /** Matches {@code rhi.MRHI_HANDLE_TEX_UI_FONT}. */
    public static final long HANDLE_TEX_UI_FONT = 0x4000_0002L;
    /** Matches {@code rhi.MRHI_HANDLE_TEX_UI_KIT}. */
    public static final long HANDLE_TEX_UI_KIT = 0x4000_0003L;
    /** Matches {@code rhi.MRHI_HANDLE_TEX_UI_ITEM}. */
    public static final long HANDLE_TEX_UI_ITEM = 0x4000_0004L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_LOOK_GRADE}. */
    public static final long HANDLE_PIPE_LOOK_GRADE = 0x4000_0005L;
    /** Matches {@code rhi.MRHI_HANDLE_TEX_UI_SPRITE} (2x2 tiled 2048x2048 custom 2D sprite mega-atlas). */
    public static final long HANDLE_TEX_UI_SPRITE = 0x4000_0006L;
    /** Matches {@code rhi.MRHI_HANDLE_SAMPLER_NEAREST_REPEAT} (repeating nearest filtering). */
    public static final long HANDLE_SAMPLER_NEAREST_REPEAT = 0x4000_0007L;
    /** Matches {@code rhi.MRHI_HANDLE_SAMPLER_LINEAR_REPEAT} (repeating linear filtering). */
    public static final long HANDLE_SAMPLER_LINEAR_REPEAT = 0x4000_0008L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_V32_CUTOUT}. */
    public static final long HANDLE_PIPE_V32_CUTOUT = 0x4000_0009L;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_V32_TRANSLUCENT}. */
    public static final long HANDLE_PIPE_V32_TRANSLUCENT = 0x4000_000AL;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_VFX_XRAY}. */
    public static final long HANDLE_PIPE_VFX_XRAY = 0x4000_000BL;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_VFX_DASH_ALPHA}. */
    public static final long HANDLE_PIPE_VFX_DASH_ALPHA = 0x4000_000CL;
    /** Matches {@code rhi.MRHI_HANDLE_PIPE_VFX_DASH_ADDITIVE}. */
    public static final long HANDLE_PIPE_VFX_DASH_ADDITIVE = 0x4000_000DL;
    /** Matches {@code rhi.MRHI_HANDLE_DYN_INST_VBO} (3-frame ringed per-instance {@code Vertex32} buffer, slot 1). */
    public static final long HANDLE_DYN_INST_VBO = 0x4000_000EL;
    /** Matches {@code rhi.MRHI_HANDLE_OPAQUE_DEPTH_COPY} (lazily captured pre-translucent opaque scene depth). */
    public static final long HANDLE_OPAQUE_DEPTH_COPY = 0x4000_000FL;
    /** Matches {@code rhi.MRHI_HANDLE_FOG_UBO} (3-frame ringed 32 B {@code std140} active world fog UBO, {@code u4}). */
    public static final long HANDLE_FOG_UBO = 0x4000_0010L;
    /** Matches {@code rhi.MRHI_FIRST_USER_HANDLE}. */
    public static final long FIRST_USER_HANDLE = 16L;
    /** Upper 4-bit mask selecting disjoint user-handle {@code MRHI} namespaces. */
    public static final long NS_MASK = 0xF000_0000L;
    /** Matches {@code rhi.MRHI_NS_TEXTURE} (user-uploaded RGBA8 2D textures). */
    public static final long NS_TEXTURE = 0x3000_0000L;
    /** Matches {@code rhi.MRHI_NS_UBO} (3-frame host-ringed mod uniform buffers). */
    public static final long NS_UBO = 0x5000_0000L;
    /** {@code std140} backing byte alignment for {@code Gpu.ubo_create} buffers (matches {@code marrow.GPU_UBO_ALIGN_BYTES}). */
    public static final int USER_UBO_ALIGN_BYTES = 16;
    /** Maximum logical/aligned byte size for a mod-owned ringed UBO (matches {@code marrow.GPU_UBO_MAX_BYTES}, 64 KiB). */
    public static final int MAX_USER_UBO_BYTES = 65_536;
    /** Maximum concurrent live mod-owned ringed UBOs (matches {@code marrow.GPU_UBO_MAX_LIVE}). */
    public static final int MAX_USER_UBOS = 128;
    /** Valid {@code flags} bitmask for {@link #RES_CREATE_POST_PASS}: {@code blend@0..7 | readsDepth@8 | bindingLayout@16..23}. */
    public static final int POST_PASS_FLAGS_MASK = 0x00FF_01FF;
    /** Matches {@code rhi.MRHI_FRAME_UBO_BASE_BYTES} (unchanged backwards-compatible prefix {@code 0..128}). */
    public static final int FRAME_UBO_BASE_BYTES = 128;
    /** Matches {@code rhi.MRHI_FRAME_UBO_BYTES} (128 B base prefix + 128 B additive atmosphere snapshot). */
    public static final int FRAME_UBO_BYTES = 256;
    /** Matches {@code rhi.MRHI_LIGHTS_UBO_BYTES} (16 B header + 16 * 32 B lights). */
    public static final int LIGHTS_UBO_BYTES = 528;
    /** Matches {@code rhi.MRHI_FOG_UBO_BYTES} ({@code vec4 fogColor} + {@code vec4 fogRanges}, {@code std140}). */
    public static final int FOG_UBO_BYTES = 32;
    /** Matches {@code rhi.MRHI_BONES_UBO_BYTES} (256 * 48 B row-major mat3x4). */
    public static final int BONES_UBO_BYTES = 12_288;
    /** Per-slot capacity of {@link #HANDLE_DYN_VBO} (1 MiB). */
    public static final int DYN_VBO_BYTES = 1024 * 1024;
    /** Per-slot capacity of {@link #HANDLE_DYN_IBO} (1 MiB). */
    public static final int DYN_IBO_BYTES = 1024 * 1024;
    /** Per-slot capacity of {@link #HANDLE_DYN_INST_VBO} (1 MiB, matches {@code rhi.MRHI_DYN_INST_VBO_BYTES}). */
    public static final int DYN_INST_VBO_BYTES = 1024 * 1024;
    /** Ring-buffer depth eliminating write-after-read hazards across in-flight frames. */
    private static final int RING_FRAMES = 3;
    /** SPIR-V little-endian magic word. */
    public static final int SPIRV_MAGIC = 0x0723_0203;
    private static final int MAX_UNIFORM_SLOTS = 32;

    private static final class RingedUbo {
        final long handle;
        final int alignedSize;
        final GpuBuffer[] ring = new GpuBuffer[RING_FRAMES];
        final ByteBuffer shadow;
        int slot;
        long lastUploadEpoch = -1L;
        boolean everUploaded;
        boolean dirty;
        int dirtyMin;
        int dirtyMax;

        RingedUbo(long handle, int alignedSize) {
            this.handle = handle;
            this.alignedSize = alignedSize;
            this.shadow = ByteBuffer.allocateDirect(alignedSize).order(ByteOrder.LITTLE_ENDIAN);
            this.dirtyMin = alignedSize;
            this.dirtyMax = 0;
        }

        void markDirty(int off, int len) {
            if (off < dirtyMin) dirtyMin = off;
            int end = off + len;
            if (end > dirtyMax) dirtyMax = end;
            dirty = true;
        }

        void close() {
            dirty = false;
            dirtyMin = alignedSize;
            dirtyMax = 0;
            for (int i = 0; i < RING_FRAMES; i++) {
                if (ring[i] != null) {
                    ring[i].close();
                    ring[i] = null;
                }
            }
        }
    }

    private final Long2ObjectOpenHashMap<GpuBuffer> buffers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<RingedUbo> ringedUbos = new Long2ObjectOpenHashMap<>();
    private final ArrayList<RingedUbo> dirtyUbos = new ArrayList<>();
    private long uboFrameEpoch = 1L;
    private boolean uboEpochAdvancedByBeginFrame;
    private boolean uboEpochReadyThisWorldPost;
    private final Long2ObjectOpenHashMap<GpuTexture> textures = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<GpuTextureView> views = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<GpuSampler> samplers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<CompiledRenderPipeline> pipelines = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet pipelinesWithoutSceneColor = new LongOpenHashSet();
    private final LongOpenHashSet warnedSkippedPipelines = new LongOpenHashSet();
    private final Map<List<GpuFormat>, RenderPassLayout> layoutCache = new HashMap<>();
    private final String[] uniformNames = new String[MAX_UNIFORM_SLOTS];
    /** {@code CMD_MRHI_RESOURCE} sub-op: compile custom 24 B VFX SPIR-V material pipeline. */
    public static final int RES_CREATE_MATERIAL_VFX = 1;
    /** {@code CMD_MRHI_RESOURCE} sub-op: compile custom fullscreen SPIR-V post pass. */
    public static final int RES_CREATE_POST_PASS = 2;
    /** {@code CMD_MRHI_RESOURCE} sub-op: destroy a user-owned pipeline handle. */
    public static final int RES_DESTROY_PIPELINE = 3;
    /** {@code CMD_MRHI_RESOURCE} sub-op: create a user-owned GPU buffer. */
    public static final int RES_CREATE_BUFFER = 4;
    /** {@code CMD_MRHI_RESOURCE} sub-op: write a chunk into a user-owned GPU buffer. */
    public static final int RES_WRITE_BUFFER = 5;
    /** {@code CMD_MRHI_RESOURCE} sub-op: destroy a user-owned GPU buffer. */
    public static final int RES_DESTROY_BUFFER = 6;
    /** {@code CMD_MRHI_RESOURCE} sub-op: create a user-owned RGBA8 2D texture. */
    public static final int RES_CREATE_TEXTURE_RGBA8 = 7;
    /** {@code CMD_MRHI_RESOURCE} sub-op: upload contiguous RGBA8 rows into a user-owned texture. */
    public static final int RES_WRITE_TEXTURE_ROWS = 8;
    /** {@code CMD_MRHI_RESOURCE} sub-op: destroy a user-owned texture. */
    public static final int RES_DESTROY_TEXTURE = 9;
    /** {@code CMD_MRHI_RESOURCE} sub-op: update additive camera impulse offset (yaw/pitch/roll/FOV/pos). */
    public static final int RES_CAMERA_OFFSET = 10;
    /** {@code CMD_MRHI_RESOURCE} sub-op: capture post-GUI {@code MAIN_COLOR} to {@code .marrow/shot_<seq>.png}. */
    public static final int RES_CAPTURE_SCREENSHOT = 11;
    /** {@code CMD_MRHI_RESOURCE} sub-op: upload an RGBA8 sub-rectangle {@code (x, y, w, rows)} into a texture. */
    public static final int RES_WRITE_TEXTURE_SUBRECT = 12;
    /** {@code CMD_MRHI_RESOURCE} sub-op: bake an item/block icon via vanilla {@code FeatureRenderDispatcher}. */
    public static final int RES_BAKE_ITEM_ICON = 13;
    /** {@code CMD_MRHI_RESOURCE} sub-op: per-mod (or clear-all) custom terrain-pass bindings ({@code 48} B). */
    public static final int RES_TERRAIN_BINDINGS = 14;
    /** Exact byte length of one {@link #RES_TERRAIN_BINDINGS} packet ({@code 16} B header + {@code 4 * 8} B slots). */
    public static final int TERRAIN_BINDINGS_BYTES = 48;
    /** {@link #RES_TERRAIN_BINDINGS} flag clearing all mods' retained terrain-pass bindings. */
    public static final int TERRAIN_BIND_FLAG_CLEAR_ALL = 1;
    /** {@code CMD_MRHI_RESOURCE} sub-op: request same-frame pre-translucent opaque-depth capture ({@code 16} B). */
    public static final int RES_REQUEST_OPAQUE_DEPTH = 15;
    /** Exact byte length of one {@link #RES_REQUEST_OPAQUE_DEPTH} packet. */
    public static final int REQUEST_OPAQUE_DEPTH_BYTES = 16;
    private static final java.util.function.Supplier<String> DBG_MAIN_TRANSLUCENT = () -> "marrow_main_translucent";
    /** Maximum concurrent mods holding non-empty terrain-pass bindings (matches {@code marrow.GPU_TERRAIN_MAX_MODS}). */
    public static final int MAX_TERRAIN_BINDING_MODS = 32;
    private static final int TERRAIN_TEX_FLAG_LINEAR = 1;
    private static final int TERRAIN_TEX_FLAG_REPEAT = 2;
    private static final int TERRAIN_TEX_FLAG_MASK = TERRAIN_TEX_FLAG_LINEAR | TERRAIN_TEX_FLAG_REPEAT;
    /** {@code CMD_MRHI_RESOURCE} sub-op: 512-byte {@code BSV2} Bloodstream v2 shader state packet. */
    public static final int RES_BLOODSTREAM_STATE = com.marrow.hostcore.BloodstreamStatePacket.SUBOP;
    /** {@code CMD_MRHI_RESOURCE} sub-op: inline {@code BSZN} v1 {@code .bszp} bundle notification packet. */
    public static final int RES_BLOODSTREAM_ZIP = com.marrow.hostcore.BszpBundle.BSZN_SUBOP;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed far-plane override ({@code 16} B). */
    public static final int RES_FAR_PLANE = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_FAR_PLANE;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed fog override ({@code 56} B). */
    public static final int RES_FOG_OVERRIDE = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_FOG_OVERRIDE;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed cloud-range override ({@code 16} B). */
    public static final int RES_CLOUD_RANGE = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_CLOUD_RANGE;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed camera view-control override ({@code 16} B). */
    public static final int RES_CAMERA_CTRL = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_CAMERA_CTRL;
    public static final int RES_DETACHED_CAMERA = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_DETACHED_CAMERA;
    public static final int RES_CAMERA_EXT = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_CAMERA_EXT;
    /** {@code CMD_MRHI_RESOURCE} sub-op: in-world/hand 3D {@code ItemStack} batch. */
    public static final int RES_WORLD_ITEMS = com.marrow.hostcore.WorldRenderCodec.MRHI_RES_WORLD_ITEMS;
    /** {@code CMD_MRHI_RESOURCE} sub-op: in-world 3D Minecraft-font text batch. */
    public static final int RES_WORLD_TEXT = com.marrow.hostcore.WorldRenderCodec.MRHI_RES_WORLD_TEXT;
    /** {@code CMD_MRHI_RESOURCE} sub-op: {@code Ui.entity} 3D entity preview ({@code 72} B). */
    public static final int RES_UI_ENTITY = com.marrow.hostcore.WorldRenderCodec.MRHI_RES_UI_ENTITY;
    /** {@code CMD_MRHI_RESOURCE} sub-op: {@code Gpu.player_arm_draw} first-person arm ({@code 48} B). */
    public static final int RES_PLAYER_ARM = com.marrow.hostcore.WorldRenderCodec.MRHI_RES_PLAYER_ARM;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batched per-frame additive entity pose offsets. */
    public static final int RES_ENTITY_POSE = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_ENTITY_POSE;
    /** {@code CMD_MRHI_RESOURCE} sub-op: set or clear full {@code BlockState} mimic ({@code 32} B). */
    public static final int RES_BLOCK_MIMIC = com.marrow.hostcore.MimicCodec.MRHI_RES_BLOCK_MIMIC;
    /** {@code CMD_MRHI_RESOURCE} sub-op: set or clear multi-slot block material overrides. */
    public static final int RES_BLOCK_MATERIALS = com.marrow.hostcore.MimicCodec.MRHI_RES_BLOCK_MATERIALS;
    /** {@code CMD_MRHI_RESOURCE} sub-op: clear block mimic/material overrides ({@code 16} B). */
    public static final int RES_BLOCK_MIMIC_CLEAR = com.marrow.hostcore.MimicCodec.MRHI_RES_BLOCK_MIMIC_CLEAR;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed opt-in terrain quad subdivision class mask ({@code 16} B). */
    public static final int RES_TERRAIN_SUBDIV = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_TERRAIN_SUBDIV;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batched per-frame placed banner cloth shapes. */
    public static final int RES_BANNER_CLOTH = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_BANNER_CLOTH;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batched per-frame block entity pose offsets. */
    public static final int RES_BLOCK_ENTITY_POSE = com.marrow.hostcore.LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE;
    private static final int MAX_MOD_LIGHTS = 16;
    private static final ValueLayout.OfShort I16_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt I32_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong I64_LE = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat F32_LE = ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private record ScreenshotReq(long seq, int rx, int ry, int rw, int rh) {}

    /** Additive per-frame camera modifier emitted by {@code anim.CameraRig}. */
    public record CameraOffset(
        boolean active, boolean hitstop,
        float yawDeg, float pitchDeg, float rollDeg, float fovScale,
        float ox, float oy, float oz
    ) {
        public static final CameraOffset NEUTRAL = new CameraOffset(false, false, 0f, 0f, 0f, 1f, 0f, 0f, 0f);
    }

    private record QueuedStream(MemorySegment segment, boolean copySceneColor) {}

    private final ConcurrentLinkedQueue<QueuedStream> pendingStreams = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<QueuedStream> pendingUiStreams = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<QueuedStream> pendingUiOverlayStreams = new ConcurrentLinkedQueue<>();
    private volatile CameraOffset cameraOffset = CameraOffset.NEUTRAL;
    private final ConcurrentLinkedQueue<MemorySegment> pendingResources = new ConcurrentLinkedQueue<>();
    private final RenderpearlItemIconBaker iconBaker = new RenderpearlItemIconBaker();
    // Lazily allocated in Arena.global() so it outlives the never-unloaded Blood runtime cdylib (BLD-001).
    private volatile MemorySegment sharedArena;
    private final AtomicLongArray arenaDrained = new AtomicLongArray(RING_FRAMES);
    private final ConcurrentLinkedQueue<ScreenshotReq> pendingScreenshots = new ConcurrentLinkedQueue<>();
    private final AtomicLong nextHandle = new AtomicLong(FIRST_USER_HANDLE);
    private final long startNanos = System.nanoTime();

    // Render-thread-only scratch (zero per-frame heap allocation).
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f viewProjScratch = new Matrix4f();
    // View-projection the world of this frame was drawn with; only valid inside the world-post window.
    private final Matrix4f worldViewProj = new Matrix4f();
    private boolean hasWorldViewProj;
    private final float[] mat16Scratch = new float[16];
    private final ByteBuffer frameUboScratch = ByteBuffer.allocateDirect(FRAME_UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN);

    // Host-owned builtins (created lazily on first non-empty flush; dynamic buffers are 3-frame ringed).
    private final GpuBuffer[] frameUboRing = new GpuBuffer[RING_FRAMES];
    private final GpuBuffer[] dynVboRing = new GpuBuffer[RING_FRAMES];
    // Dedicated 3-frame VBO ring for post-GUI UI so 3D + UI in the same frame never halves ring depth to 1.5 frames.
    private final GpuBuffer[] uiDynVboRing = new GpuBuffer[RING_FRAMES];
    // Lazily allocated 3-frame VBO ring for elevated post-preview UI layers (popovers, drag, tooltips)
    // so split UI frames keep full 3-frame ring depth with zero same-frame WAR hazard on Vulkan or Metal 3.
    private final GpuBuffer[] uiOverlayDynVboRing = new GpuBuffer[RING_FRAMES];
    // Dedicated 3-frame VBO ring for instanced Vertex32 slot-1 records (112 B each).
    private final GpuBuffer[] dynInstVboRing = new GpuBuffer[RING_FRAMES];
    private final GpuBuffer[] dynIboRing = new GpuBuffer[RING_FRAMES];
    private final GpuBuffer[] lightsUboRing = new GpuBuffer[RING_FRAMES];
    private final boolean[] lightsSlotNonZero = new boolean[RING_FRAMES];
    private final ByteBuffer zeroLightsHeader = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN);
    private final GpuBuffer[] fogUboRing = new GpuBuffer[RING_FRAMES];
    private final ByteBuffer fogUboScratch = ByteBuffer.allocateDirect(FOG_UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    private final double[] modLightsWorldPos = new double[MAX_MOD_LIGHTS * 3];
    private final float[] modLightsData = new float[MAX_MOD_LIGHTS * 5]; // radius, r, g, b, intensity
    private int modLightsCount;
    private double lastCamX, lastCamY, lastCamZ;
    private volatile java.util.function.Consumer<ByteBuffer> bloodstreamStateSink;
    private volatile java.util.function.Consumer<ByteBuffer> atmosphereSink;
    private volatile java.util.function.Consumer<ByteBuffer> cameraSink;
    private volatile java.util.function.Consumer<ByteBuffer> worldRenderSink;
    private volatile java.util.function.Consumer<ByteBuffer> entityPoseSink;
    private volatile java.util.function.Consumer<ByteBuffer> bannerClothSink;
    private volatile java.util.function.Consumer<ByteBuffer> blockEntityPoseSink;
    private volatile java.util.function.Consumer<ByteBuffer> mimicSink;
    private volatile java.util.function.Consumer<ByteBuffer> terrainSubdivSink;
    private volatile java.util.function.BooleanSupplier postGuiOverlayPending;
    private volatile java.util.function.BiConsumer<Minecraft, HostCoreRuntime> postGuiOverlay;
    private float worldSkyDarken;
    private float worldAmbientFloor;
    private float worldNightVision;
    private float worldBrightness;
    // Active post-override world fog written to HANDLE_FOG_UBO (u4) for v32 MESH_FLAG_FOG (render thread only).
    private boolean hasWorldFog;
    private float worldFogR, worldFogG, worldFogB, worldFogA;
    private float worldFogEnvStart = Float.MAX_VALUE;
    private float worldFogEnvEnd = Float.MAX_VALUE;
    private float worldFogRdStart = Float.MAX_VALUE;
    private float worldFogRdEnd = Float.MAX_VALUE;
    // Latest unmodified vanilla atmosphere snapshot written to FrameUbo bytes 128..256 (render thread only).
    private boolean hasAtmoSnapshot;
    private float atmoFogR, atmoFogG, atmoFogB, atmoFogA;
    private float atmoSkyR, atmoSkyG, atmoSkyB, atmoSunAngle;
    private float atmoSrR, atmoSrG, atmoSrB, atmoSrA;
    private float atmoEnvStart, atmoEnvEnd, atmoRdStart, atmoRdEnd;
    private float atmoSkyEnd, atmoCloudEnd, atmoCloudHeight, atmoRainBrightness;
    private float atmoVanillaFar, atmoActiveFar, atmoDayTime01, atmoStarBrightness, atmoMoonAngle;
    private int atmoCloudColorArgb, atmoRenderDist, atmoCloudRange, atmoFogType, atmoFlags;
    private volatile java.util.function.Consumer<ByteBuffer> bloodstreamZipSink;
    private GpuBuffer bonesUbo;
    private int ringSlot;
    private boolean worldRingAdvancedThisFrame;
    private boolean sawLightsWriteThisFrame;
    private int uiRingSlot;
    private int uiOverlayRingSlot;
    private boolean activeIsUi;
    private boolean activeIsUiOverlay;
    private GpuSampler nearestSampler;
    private GpuSampler linearSampler;
    private GpuSampler nearestRepeatSampler;
    private GpuSampler linearRepeatSampler;
    private GpuTexture whiteTex;
    private GpuTextureView whiteTexView;
    private GpuBuffer dummyTerrainUbo;
    private GpuTexture dummyTerrainTex;
    private GpuTextureView dummyTerrainTexView;
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<TerrainModBindings> terrainBindings =
        new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private GpuTexture sceneCopyTex;
    private GpuTextureView sceneCopyView;
    private int sceneCopyW;
    private int sceneCopyH;
    private GpuFormat sceneCopyFmt;
    private GpuTexture opaqueDepthCopyTex;
    private GpuTextureView opaqueDepthCopyView;
    private int opaqueDepthCopyW;
    private int opaqueDepthCopyH;
    private GpuFormat opaqueDepthCopyFmt;
    private boolean opaqueDepthCopyValid;
    // Borrowed per-frame view from native Bloodstream v2 (never closed here).
    private GpuTextureView borrowedOpaqueDepthView;
    private volatile boolean opaqueDepthRequestedThisFrame;
    private boolean opaqueDepthArmedFromPrevFrame;
    private boolean opaqueDepthUsedThisFrame;
    private boolean warnedOpaqueDepthFail;
    private GpuDevice activeDevice;
    private int activeWidth;
    private int activeHeight;
    private HostCoreRuntime activeRuntime;
    private final RenderpearlMrhiReplayer.SceneColorCopy sceneCopyPolicy = new RenderpearlMrhiReplayer.SceneColorCopy() {
        @Override public long mainColorHandle() { return HANDLE_MAIN_COLOR; }
        @Override public long sceneColorCopyHandle() { return HANDLE_SCENE_COLOR_COPY; }
        @Override public boolean pipelineReadsSceneColor(long pipelineHandle) {
            return RenderpearlWorldBridge.this.pipelineReadsSceneColor(pipelineHandle);
        }
        @Override public void copySceneColor(CommandEncoder encoder) {
            copyMainColorToSceneCopy(activeDevice, encoder, mainColorView, activeWidth, activeHeight);
        }
        @Override public GpuTextureView unusedSceneColorView() {
            return whiteTexView;
        }
        @Override public void onSkippedPipeline(long pipelineHandle) {
            if (activeRuntime != null && warnedSkippedPipelines.add(pipelineHandle)) {
                activeRuntime.diagnostics().warn(
                    "MRHI_POST_SKIP",
                    "Skipped post pass with missing or closed pipeline handle=" + pipelineHandle
                );
            }
        }
    };
    private GpuFormat pipeColorFmt;
    private GpuFormat pipeDepthFmt;
    private CompiledRenderPipeline pipeVfxAlpha;
    private CompiledRenderPipeline pipeVfxAdditive;
    private CompiledRenderPipeline pipeVfxXray;
    private CompiledRenderPipeline pipeVfxDashAlpha;
    private CompiledRenderPipeline pipeVfxDashAdditive;
    private CompiledRenderPipeline pipeV32Opaque;
    private CompiledRenderPipeline pipeV32Cutout;
    private CompiledRenderPipeline pipeV32Translucent;
    private CompiledRenderPipeline pipeDecalAlpha;
    private CompiledRenderPipeline pipeUi48;
    private CompiledRenderPipeline pipeLookGrade;

    // Borrowed per-frame views from Minecraft's mainRenderTarget (never closed here).
    private GpuTextureView mainColorView;
    private GpuTextureView mainDepthView;

    private long replayedStreams;
    private long replayedCommands;
    private long failedStreams;

    public RenderpearlWorldBridge() {
        for (int i = 0; i < MAX_UNIFORM_SLOTS; i++) {
            uniformNames[i] = "u" + i;
        }
    }

    /** Installs the host {@code item_key -> ItemStack} resolver used by {@link #RES_BAKE_ITEM_ICON}. */
    public void setItemIconResolver(java.util.function.LongFunction<net.minecraft.world.item.ItemStack> resolver) {
        iconBaker.setResolver(resolver);
    }

    /** Installs the immediate sink for {@link #RES_BLOODSTREAM_STATE} (512-byte {@code BSV2}) packets. */
    public void setBloodstreamStateSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.bloodstreamStateSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_FAR_PLANE}, {@link #RES_FOG_OVERRIDE}, and {@link #RES_CLOUD_RANGE}. */
    public void setAtmosphereSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.atmosphereSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_CAMERA_CTRL}. */
    public void setCameraSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.cameraSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_WORLD_ITEMS}, {@link #RES_WORLD_TEXT}, {@link #RES_UI_ENTITY}, and {@link #RES_PLAYER_ARM}. */
    public void setWorldRenderSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.worldRenderSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_ENTITY_POSE}. */
    public void setEntityPoseSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.entityPoseSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_BANNER_CLOTH}. */
    public void setBannerClothSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.bannerClothSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_BLOCK_ENTITY_POSE}. */
    public void setBlockEntityPoseSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.blockEntityPoseSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_BLOCK_MIMIC}, {@link #RES_BLOCK_MATERIALS}, and {@link #RES_BLOCK_MIMIC_CLEAR}. */
    public void setMimicSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.mimicSink = sink;
    }

    /** Installs the immediate sink for {@link #RES_TERRAIN_SUBDIV}. */
    public void setTerrainSubdivSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.terrainSubdivSink = sink;
    }

    /**
     * Installs a callback invoked after base {@code ui48} replay and before elevated {@code ui48}
     * overlay streams ({@link #SUBMIT_FLAG_POST_GUI_OVERLAY}) and {@code /screenshot} readback.
     */
    public void setPostGuiOverlay(
        java.util.function.BooleanSupplier pending,
        java.util.function.BiConsumer<Minecraft, HostCoreRuntime> renderer
    ) {
        this.postGuiOverlayPending = pending;
        this.postGuiOverlay = renderer;
    }

    /** Installs the immediate sink for {@link #RES_BLOODSTREAM_ZIP} ({@code BSZN} v1) packets. */
    public void setBloodstreamZipSink(java.util.function.Consumer<ByteBuffer> sink) {
        this.bloodstreamZipSink = sink;
    }

    /**
     * Copies up to 16 active Marrow mod dynamic point lights (shifted to be relative to
     * {@code (camX, camY, camZ)}) into {@code out128} as 8 floats per light:
     * {@code (px, py, pz, radius, r, g, b, intensity)}. Returns the copied count ({@code 0..16}).
     */
    public int copyModLights(double camX, double camY, double camZ, float[] out128) {
        int n = modLightsCount;
        if (n <= 0 || out128 == null) {
            return 0;
        }
        int cap = Math.min(n, Math.min(MAX_MOD_LIGHTS, out128.length >>> 3));
        for (int i = 0; i < cap; i++) {
            int p = i * 3;
            int d = i * 5;
            int o = i << 3;
            out128[o] = (float) (modLightsWorldPos[p] - camX);
            out128[o + 1] = (float) (modLightsWorldPos[p + 1] - camY);
            out128[o + 2] = (float) (modLightsWorldPos[p + 2] - camZ);
            out128[o + 3] = modLightsData[d];
            out128[o + 4] = modLightsData[d + 1];
            out128[o + 5] = modLightsData[d + 2];
            out128[o + 6] = modLightsData[d + 3];
            out128[o + 7] = modLightsData[d + 4];
        }
        return cap;
    }

    /** Allocates a fresh non-reserved handle ID ({@code >= 16}). */
    public long allocateHandle() {
        return nextHandle.getAndIncrement();
    }

    /** Returns total successfully replayed {@code MRHI} streams. */
    public long replayedStreams() { return replayedStreams; }

    /** Returns total executed {@code MRHI} command records. */
    public long replayedCommands() { return replayedCommands; }

    /** Returns total quarantined {@code MRHI} streams rejected with {@code MrhiException}. */
    public long failedStreams() { return failedStreams; }

    /** Overrides the Renderpearl uniform name mapped to {@code slot} ({@code 0..31}). */
    public void setUniformName(int slot, String name) {
        if (slot < 0 || slot >= MAX_UNIFORM_SLOTS) {
            throw new IllegalArgumentException("Uniform slot out of range: " + slot);
        }
        uniformNames[slot] = Objects.requireNonNull(name, "name");
    }

    /**
     * Validates a SPIR-V module header and copies {@code spvBytes} into a {@link MemoryUtil#memAlloc}
     * buffer before calling {@link GpuDevice#createSpvModule}, because {@code FrontendGpuDevice}
     * frees the buffer with {@link MemoryUtil#memFree}.
     */
    public static SpvModule createSpvModule(
        GpuDevice device, String name, byte[] spvBytes, ShaderType type, String entryPoint
    ) throws ShaderCompileException {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(spvBytes, "spvBytes");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(entryPoint, "entryPoint");
        if (spvBytes.length < 20 || (spvBytes.length & 3) != 0) {
            throw new IllegalArgumentException("Invalid SPIR-V byte length: " + spvBytes.length);
        }
        int magic = (spvBytes[0] & 0xFF)
            | ((spvBytes[1] & 0xFF) << 8)
            | ((spvBytes[2] & 0xFF) << 16)
            | ((spvBytes[3] & 0xFF) << 24);
        if (magic != SPIRV_MAGIC) {
            throw new IllegalArgumentException("Bad SPIR-V magic: 0x" + Integer.toHexString(magic));
        }
        ByteBuffer nativeBuf = MemoryUtil.memAlloc(spvBytes.length);
        boolean transferred = false;
        try {
            nativeBuf.put(spvBytes).flip();
            SpvModule mod = device.createSpvModule(name, nativeBuf, type, entryPoint);
            transferred = true;
            return mod;
        } finally {
            if (!transferred) {
                MemoryUtil.memFree(nativeBuf);
            }
        }
    }

    private static void requireUserHandle(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0) {
            throw new IllegalArgumentException("Handle is in reserved MRHI range (0..15): " + handle);
        }
    }

    /** Returns {@code true} when {@code handle} belongs to the 3-frame ringed mod UBO namespace ({@link #NS_UBO}). */
    public static boolean isRingedUboHandle(long handle) {
        return (handle & ~0xFFFF_FFFFL) == 0L && (handle & NS_MASK) == NS_UBO && (handle & 0x0FFF_FFFFL) != 0L;
    }

    /** Returns the number of live 3-frame host-ringed mod UBOs. */
    public int ringedUboCount() {
        return ringedUbos.size();
    }

    /**
     * Updates the unmodified vanilla atmosphere snapshot written into {@code FrameUbo} bytes
     * {@code 128..256} (matching {@code Gpu.atmosphere_info()}). Zero heap allocations.
     */
    public void setAtmosphereSnapshot(
        float fogR, float fogG, float fogB, float fogA,
        float skyR, float skyG, float skyB, float sunAngle,
        float srR, float srG, float srB, float srA,
        float envStart, float envEnd, float rdStart, float rdEnd,
        float skyEnd, float cloudEnd, float cloudHeight, float rainBrightness,
        float vanillaDepthFar, float activeDepthFar, float dayTime01, float starBrightness, float moonAngle,
        int cloudColorArgb, int renderDistance, int cloudRange, int fogType, int flags
    ) {
        this.atmoFogR = finiteOrZero(fogR);
        this.atmoFogG = finiteOrZero(fogG);
        this.atmoFogB = finiteOrZero(fogB);
        this.atmoFogA = finiteOrZero(fogA);
        this.atmoSkyR = finiteOrZero(skyR);
        this.atmoSkyG = finiteOrZero(skyG);
        this.atmoSkyB = finiteOrZero(skyB);
        this.atmoSunAngle = finiteOrZero(sunAngle);
        this.atmoSrR = finiteOrZero(srR);
        this.atmoSrG = finiteOrZero(srG);
        this.atmoSrB = finiteOrZero(srB);
        this.atmoSrA = finiteOrZero(srA);
        this.atmoEnvStart = finiteOrZero(envStart);
        this.atmoEnvEnd = finiteOrZero(envEnd);
        this.atmoRdStart = finiteOrZero(rdStart);
        this.atmoRdEnd = finiteOrZero(rdEnd);
        this.atmoSkyEnd = finiteOrZero(skyEnd);
        this.atmoCloudEnd = finiteOrZero(cloudEnd);
        this.atmoCloudHeight = finiteOrZero(cloudHeight);
        this.atmoRainBrightness = finiteOrZero(rainBrightness);
        this.atmoVanillaFar = finiteOrZero(vanillaDepthFar);
        this.atmoActiveFar = finiteOrZero(activeDepthFar);
        this.atmoDayTime01 = finiteOrZero(dayTime01);
        this.atmoStarBrightness = finiteOrZero(starBrightness);
        this.atmoMoonAngle = finiteOrZero(moonAngle);
        this.atmoCloudColorArgb = cloudColorArgb;
        this.atmoRenderDist = Math.max(0, Math.min(0xFFFF, renderDistance));
        this.atmoCloudRange = Math.max(0, Math.min(0xFFFF, cloudRange));
        this.atmoFogType = fogType & 0xFF;
        this.atmoFlags = flags & 0xFF;
        this.hasAtmoSnapshot = true;
    }

    /** Clears the cached {@code FrameUbo} atmosphere snapshot (bytes {@code 128..256} write as zero). */
    public void clearAtmosphereSnapshot() {
        this.hasAtmoSnapshot = false;
    }

    /**
     * Updates the active post-override world fog written into {@link #HANDLE_FOG_UBO} ({@code u4},
     * 32 B {@code std140}) for {@code MESH_FLAG_FOG} draws. Non-finite color channels reset to the
     * safe no-fog default; a non-finite range endpoint disables only that range pair
     * ({@link Float#MAX_VALUE}). Zero heap allocations.
     */
    public void setWorldFog(
        float fogR, float fogG, float fogB, float fogA,
        float envStart, float envEnd, float rdStart, float rdEnd
    ) {
        if (!Float.isFinite(fogR) || !Float.isFinite(fogG) || !Float.isFinite(fogB) || !Float.isFinite(fogA)) {
            clearWorldFog();
            return;
        }
        this.worldFogR = fogR;
        this.worldFogG = fogG;
        this.worldFogB = fogB;
        this.worldFogA = Math.max(0.0f, Math.min(1.0f, fogA));
        if (Float.isFinite(envStart) && Float.isFinite(envEnd)) {
            this.worldFogEnvStart = envStart;
            this.worldFogEnvEnd = envEnd;
        } else {
            this.worldFogEnvStart = Float.MAX_VALUE;
            this.worldFogEnvEnd = Float.MAX_VALUE;
        }
        if (Float.isFinite(rdStart) && Float.isFinite(rdEnd)) {
            this.worldFogRdStart = rdStart;
            this.worldFogRdEnd = rdEnd;
        } else {
            this.worldFogRdStart = Float.MAX_VALUE;
            this.worldFogRdEnd = Float.MAX_VALUE;
        }
        this.hasWorldFog = true;
    }

    /**
     * Updates the active world fog from a post-override {@link net.minecraft.client.renderer.fog.FogData},
     * or resets to the safe no-fog default when {@code fog} or {@code fog.color} is {@code null}.
     */
    public void setWorldFog(net.minecraft.client.renderer.fog.FogData fog) {
        if (fog == null || fog.color == null) {
            clearWorldFog();
            return;
        }
        setWorldFog(
            fog.color.x, fog.color.y, fog.color.z, fog.color.w,
            fog.environmentalStart, fog.environmentalEnd,
            fog.renderDistanceStart, fog.renderDistanceEnd
        );
    }

    /** Resets the cached active world fog to the safe no-fog default (alpha {@code 0}, {@link Float#MAX_VALUE} ranges). */
    public void clearWorldFog() {
        this.hasWorldFog = false;
        this.worldFogR = 0.0f;
        this.worldFogG = 0.0f;
        this.worldFogB = 0.0f;
        this.worldFogA = 0.0f;
        this.worldFogEnvStart = Float.MAX_VALUE;
        this.worldFogEnvEnd = Float.MAX_VALUE;
        this.worldFogRdStart = Float.MAX_VALUE;
        this.worldFogRdEnd = Float.MAX_VALUE;
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static boolean isBuiltinBuffer(long handle) {
        return handle == HANDLE_DYN_INST_VBO || handle == HANDLE_FOG_UBO;
    }

    public void registerBuffer(long handle, GpuBuffer buf) {
        requireUserHandle(handle);
        if (isBuiltinBuffer(handle)) {
            throw new IllegalArgumentException("Handle is a built-in MRHI buffer: " + handle);
        }
        RingedUbo prevUbo = ringedUbos.remove(handle);
        if (prevUbo != null) prevUbo.close();
        GpuBuffer prev = buffers.put(handle, Objects.requireNonNull(buf, "buf"));
        if (prev != null && prev != buf) prev.close();
    }

    public boolean destroyBuffer(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0 || isBuiltinBuffer(handle)) return false;
        RingedUbo prevUbo = ringedUbos.remove(handle);
        if (prevUbo != null) {
            prevUbo.close();
        }
        GpuBuffer prev = buffers.remove(handle);
        if (prev != null) {
            prev.close();
        }
        if (prevUbo != null || prev != null) {
            pruneTerrainBindingsForHandle(TerrainShaderHooks.BIND_UBO, handle);
            return true;
        }
        return false;
    }

    private static boolean isBuiltinTexture(long handle) {
        return handle == HANDLE_OPAQUE_DEPTH_COPY;
    }

    public void registerTexture(long handle, GpuTexture tex, GpuTextureView view) {
        requireUserHandle(handle);
        if (isBuiltinTexture(handle)) {
            throw new IllegalArgumentException("Handle is a built-in MRHI texture: " + handle);
        }
        GpuTextureView prevV = views.put(handle, Objects.requireNonNull(view, "view"));
        GpuTexture prevT = textures.put(handle, Objects.requireNonNull(tex, "tex"));
        if (prevV != null && prevV != view) prevV.close();
        if (prevT != null && prevT != tex) prevT.close();
    }

    public boolean destroyTexture(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0 || isBuiltinTexture(handle)) return false;
        GpuTextureView prevV = views.remove(handle);
        GpuTexture prevT = textures.remove(handle);
        if (prevV != null) prevV.close();
        if (prevT != null) prevT.close();
        if (prevV != null || prevT != null) {
            pruneTerrainBindingsForHandle(TerrainShaderHooks.BIND_TEXTURE, handle);
            return true;
        }
        return false;
    }

    private static boolean isBuiltinRepeatSampler(long handle) {
        return handle == HANDLE_SAMPLER_NEAREST_REPEAT || handle == HANDLE_SAMPLER_LINEAR_REPEAT;
    }

    public void registerSampler(long handle, GpuSampler sampler) {
        requireUserHandle(handle);
        if (isBuiltinRepeatSampler(handle)) {
            throw new IllegalArgumentException("Handle is a built-in MRHI sampler: " + handle);
        }
        GpuSampler prev = samplers.put(handle, Objects.requireNonNull(sampler, "sampler"));
        if (prev != null && prev != sampler) prev.close();
    }

    public boolean destroySampler(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0 || isBuiltinRepeatSampler(handle)) return false;
        GpuSampler prev = samplers.remove(handle);
        if (prev == null) return false;
        prev.close();
        return true;
    }

    private static boolean isBuiltinV32Pipeline(long handle) {
        return handle == HANDLE_PIPE_V32_CUTOUT || handle == HANDLE_PIPE_V32_TRANSLUCENT;
    }

    private static boolean isReservedBuiltinPipeline(long handle) {
        return Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0
            || isBuiltinV32Pipeline(handle)
            || handle == HANDLE_PIPE_VFX_XRAY
            || handle == HANDLE_PIPE_VFX_DASH_ALPHA
            || handle == HANDLE_PIPE_VFX_DASH_ADDITIVE
            || handle == HANDLE_PIPE_UI48
            || handle == HANDLE_PIPE_LOOK_GRADE;
    }

    public void registerPipeline(long handle, CompiledRenderPipeline pipeline) {
        registerPipeline(handle, pipeline, true);
    }

    /**
     * Registers a user-owned pipeline and records whether its shader may statically read
     * {@link #HANDLE_SCENE_COLOR_COPY} ({@code u1}).
     */
    public void registerPipeline(long handle, CompiledRenderPipeline pipeline, boolean readsSceneColor) {
        requireUserHandle(handle);
        if (isReservedBuiltinPipeline(handle)) {
            throw new IllegalArgumentException("Handle is a built-in MRHI pipeline: " + handle);
        }
        CompiledRenderPipeline prev = pipelines.put(handle, Objects.requireNonNull(pipeline, "pipeline"));
        if (readsSceneColor) {
            pipelinesWithoutSceneColor.remove(handle);
        } else {
            pipelinesWithoutSceneColor.add(handle);
        }
        warnedSkippedPipelines.remove(handle);
        if (prev != null && prev != pipeline) prev.close();
    }

    /** Returns {@code true} when {@code handle} may statically read {@link #HANDLE_SCENE_COLOR_COPY} ({@code u1}). */
    public boolean pipelineReadsSceneColor(long handle) {
        return !pipelinesWithoutSceneColor.contains(handle);
    }

    public boolean destroyPipeline(long handle) {
        if (isReservedBuiltinPipeline(handle)) return false;
        pipelinesWithoutSceneColor.remove(handle);
        warnedSkippedPipelines.remove(handle);
        CompiledRenderPipeline prev = pipelines.remove(handle);
        if (prev == null) return false;
        prev.close();
        return true;
    }

    /** Returns the latest additive camera offset from {@code anim.CameraRig}. */
    public CameraOffset cameraOffset() { return cameraOffset; }

    /** Sets the additive camera offset (applied in {@link #applyCameraOffset}). */
    public void setCameraOffset(CameraOffset offset) {
        this.cameraOffset = offset != null ? offset : CameraOffset.NEUTRAL;
    }

    /** Applies the active additive {@link CameraOffset} (including roll and FOV kick) to {@code state}. */
    public void applyCameraOffset(net.minecraft.client.renderer.state.level.CameraRenderState state) {
        CameraOffset co = this.cameraOffset;
        if (state == null || !co.active()) return;
        if (co.ox() != 0f || co.oy() != 0f || co.oz() != 0f) {
            state.pos = state.pos.add(co.ox(), co.oy(), co.oz());
        }
        if (co.yawDeg() != 0f || co.pitchDeg() != 0f || co.rollDeg() != 0f) {
            float ry = (float) Math.toRadians(-co.yawDeg());
            float rx = (float) Math.toRadians(-co.pitchDeg());
            float rz = (float) Math.toRadians(co.rollDeg());
            state.orientation.rotateYXZ(ry, rx, rz);
            state.viewRotationMatrix.rotation(new org.joml.Quaternionf(state.orientation).conjugate());
            state.yRot += co.yawDeg();
            state.xRot += co.pitchDeg();
        }
        if (co.fovScale() != 1.0f && co.fovScale() >= 0.3f && co.fovScale() <= 2.0f) {
            float inv = 1.0f / co.fovScale();
            state.projectionMatrix.scaleLocal(inv, inv, 1.0f);
        }
    }

    /** Queues an {@code MRHI} v1 command stream to replay at the next {@link #flushWorldPost}. */
    public void enqueueStream(MemorySegment stream) {
        enqueueStream(stream, false);
    }

    /** Queues an {@code MRHI} v1 command stream, refreshing {@code SCENE_COLOR_COPY} before each draw that reads {@code u1} when {@code copySceneColor} is {@code true}. */
    public void enqueueStream(MemorySegment stream, boolean copySceneColor) {
        enqueueStream(stream, copySceneColor, false);
    }

    /** Queues an {@code MRHI} v1 stream for either post-world (3D) or post-GUI (2D UI) replay. */
    public void enqueueStream(MemorySegment stream, boolean copySceneColor, boolean postGui) {
        enqueueStream(stream, copySceneColor, postGui, false);
    }

    /**
     * Queues an {@code MRHI} v1 stream for post-world (3D), base post-GUI (2D UI), or elevated
     * post-preview 2D UI replay (when both {@code postGui} and {@code postGuiOverlay} are {@code true}).
     */
    public void enqueueStream(MemorySegment stream, boolean copySceneColor, boolean postGui, boolean postGuiOverlay) {
        Objects.requireNonNull(stream, "stream");
        ConcurrentLinkedQueue<QueuedStream> target = !postGui
            ? pendingStreams
            : (postGuiOverlay ? pendingUiOverlayStreams : pendingUiStreams);
        target.add(new QueuedStream(stream, copySceneColor));
    }

    /** Replays queued post-GUI 2D UI {@code MRHI} streams and services {@code /screenshot} readbacks. */
    public int flushPostGui(Minecraft mc, HostCoreRuntime runtime) {
        if (mc == null) return 0;
        if (mc.level == null && !pendingStreams.isEmpty()) {
            discardStreams(pendingStreams);
        }
        java.util.function.BooleanSupplier ovPending = this.postGuiOverlayPending;
        boolean hasOverlay = (ovPending != null && ovPending.getAsBoolean())
            || Mc264TooltipBridge.hasPendingPostGuiShowItem(mc);
        if (pendingUiStreams.isEmpty() && pendingUiOverlayStreams.isEmpty()
            && pendingResources.isEmpty() && pendingScreenshots.isEmpty()
            && !iconBaker.hasPending() && !hasOverlay && !Mc264FrameReadback.hasPendingWork()) return 0;
        GpuDevice device = RenderSystem.tryGetDevice();
        RenderTarget rt = mc.gameRenderer != null ? mc.gameRenderer.mainRenderTarget() : null;
        if (device == null || rt == null || rt.getColorTextureView() == null) {
            discardStreams(pendingUiStreams);
            discardStreams(pendingUiOverlayStreams);
            return 0;
        }
        GpuTextureView color = rt.getColorTextureView();
        GpuTextureView depth = rt.getDepthTextureView();
        // Drain pendingResources before iconBaker.drain so RES_WRITE_TEXTURE_SUBRECT and
        // RES_BAKE_ITEM_ICON apply in strict FIFO order (both I -> F and F -> I keep the latest owner).
        if (!pendingResources.isEmpty()) {
            activeDevice = device;
            mainColorView = color;
            mainDepthView = depth;
            activeIsUi = true;
            try {
                ensurePipelineFormats(color, depth);
                drainResourceCommands(device, device.createCommandEncoder(), runtime);
            } finally {
                activeDevice = null;
                mainColorView = null;
                mainDepthView = null;
                activeIsUi = false;
            }
        }
        if (iconBaker.hasPending()) {
            iconBaker.drain(mc, device, this, runtime);
        }
        RenderFrameSync rfs = runtime != null ? runtime.renderFrameSync() : null;
        int cmds = flushPostGuiQueues(mc, device, color, depth, rt.width, rt.height, rfs, runtime);
        if (Mc264TooltipBridge.hasPendingPostGuiShowItem(mc)) {
            Mc264TooltipBridge.flushPostGuiShowItem(mc);
        }
        Mc264FrameReadback.onPostGui(mc, runtime);
        if (!pendingScreenshots.isEmpty() && runtime != null && runtime.gameDir() != null) {
            serviceScreenshots(device, rt.getColorTextureView().texture(), rt.width, rt.height, runtime);
        }
        return cmds;
    }

    /**
     * Replays base post-GUI {@code ui48} streams, runs the 3D preview {@code postGuiOverlay}
     * callback, and then replays any elevated {@code ui48} overlay streams (popovers, dragged
     * stacks, tooltips) without opening an extra pass when no overlay stream is queued.
     */
    int flushPostGuiQueues(
        Minecraft mc, GpuDevice device, GpuTextureView color, GpuTextureView depth,
        int width, int height, RenderFrameSync rfs, HostCoreRuntime runtime
    ) {
        // Defer encoder.submit() to Minecraft.renderFrame() to avoid a mid-frame GPU drain on the singleton encoder.
        int cmds = flushQueue(pendingUiStreams, device, color, depth, width, height, rfs, runtime, true, false, false, false, false);
        java.util.function.BiConsumer<Minecraft, HostCoreRuntime> ov = this.postGuiOverlay;
        if (ov != null) {
            ov.accept(mc, runtime);
        }
        if (!pendingUiOverlayStreams.isEmpty()) {
            cmds += flushQueue(pendingUiOverlayStreams, device, color, depth, width, height, rfs, runtime, true, true, false, false, false);
        }
        return cmds;
    }

    private void serviceScreenshots(GpuDevice device, GpuTexture colorTex, int w, int h, HostCoreRuntime runtime) {
        if (w <= 0 || h <= 0 || colorTex.getFormat() != GpuFormat.RGBA8_UNORM) {
            pendingScreenshots.clear();
            return;
        }
        long totalBytes = (long) w * (long) h * 4L;
        if (totalBytes > 64L * 1024L * 1024L) { pendingScreenshots.clear(); return; }
        GpuBuffer rb = device.createBuffer(() -> "marrow_shot_rb", GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, totalBytes);
        try {
            CommandEncoder enc = device.createCommandEncoder();
            enc.copyTextureToBuffer(colorTex, rb, 0L, 0, 0, 0, w, h);
            var fence = enc.createFence();
            // Keep submit() here because fence.awaitCompletion() blocks synchronously for this readback.
            enc.submit();
            boolean ok;
            try { ok = fence.awaitCompletion(5_000_000_000L); } finally { fence.close(); }
            if (!ok) { pendingScreenshots.clear(); return; }
            java.nio.file.Path dir = runtime.gameDir().resolve(".marrow");
            java.nio.file.Files.createDirectories(dir);
            try (var mv = rb.slice().map(true, false)) {
                ByteBuffer src = mv.data();
                ScreenshotReq req;
                while ((req = pendingScreenshots.poll()) != null) {
                    int rx = Math.max(0, Math.min(w - 1, req.rx()));
                    int ry = Math.max(0, Math.min(h - 1, req.ry()));
                    int rw = Math.max(1, Math.min(w - rx, req.rw()));
                    int rh = Math.max(1, Math.min(h - ry, req.rh()));
                    byte[] png = encodePngRgba8BottomUp(src, w, h, rx, ry, rw, rh);
                    java.nio.file.Path tmp = dir.resolve("shot_" + req.seq() + ".tmp");
                    java.nio.file.Path dst = dir.resolve("shot_" + req.seq() + ".png");
                    java.nio.file.Files.write(tmp, png);
                    try {
                        java.nio.file.Files.move(tmp, dst,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                        java.nio.file.Files.move(tmp, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } catch (Throwable t) {
            runtime.diagnostics().warn("MRHI_SHOT_FAIL", "Renderpearl screenshot readback failed: " + t.getMessage());
            pendingScreenshots.clear();
        } finally {
            rb.close();
        }
    }

    /** Zero-AWT RGBA8 PNG encoder (safe on macOS {@code -XstartOnFirstThread}); flips bottom-up rows to top-down. */
    static byte[] encodePngRgba8BottomUp(ByteBuffer src, int srcW, int srcH, int rx, int ry, int rw, int rh) {
        int rowBytes = rw * 4;
        byte[] raw = new byte[(rowBytes + 1) * rh];
        int srcStride = srcW * 4;
        for (int y = 0; y < rh; y++) {
            int srcY = srcH - 1 - (ry + y);
            int dstOff = y * (rowBytes + 1);
            raw[dstOff] = 0; // PNG filter type 0 (None)
            int srcOff = srcY * srcStride + rx * 4;
            src.get(srcOff, raw, dstOff + 1, rowBytes);
            // Force opaque alpha to match framebuffer presentation.
            for (int x = 3; x < rowBytes; x += 4) raw[dstOff + 1 + x] = (byte) 0xFF;
        }
        java.util.zip.Deflater def = new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
        java.io.ByteArrayOutputStream idat = new java.io.ByteArrayOutputStream(Math.max(1024, raw.length / 4));
        try {
            def.setInput(raw);
            def.finish();
            byte[] buf = new byte[16384];
            while (!def.finished()) {
                int n = def.deflate(buf);
                if (n > 0) idat.write(buf, 0, n);
            }
        } finally {
            def.end();
        }
        byte[] idatBytes = idat.toByteArray();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(64 + idatBytes.length);
        out.writeBytes(new byte[] { (byte) 137, 80, 78, 71, 13, 10, 26, 10 });
        byte[] ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN)
            .putInt(rw).putInt(rh).put((byte) 8).put((byte) 6).put((byte) 0).put((byte) 0).put((byte) 0).array();
        writePngChunk(out, new byte[] { 'I', 'H', 'D', 'R' }, ihdr);
        writePngChunk(out, new byte[] { 'I', 'D', 'A', 'T' }, idatBytes);
        writePngChunk(out, new byte[] { 'I', 'E', 'N', 'D' }, new byte[0]);
        return out.toByteArray();
    }

    private static void writePngChunk(java.io.ByteArrayOutputStream out, byte[] type, byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(type);
        crc.update(data);
        byte[] lenB = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.length).array();
        byte[] crcB = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt((int) crc.getValue()).array();
        out.writeBytes(lenB);
        out.writeBytes(type);
        out.writeBytes(data);
        out.writeBytes(crcB);
    }

    /** Allocates (once) and returns the {@code "addr:len"} config string for the 3-frame shared {@code MRHI} arena. */
    public synchronized String ensureSharedArenaConfig() {
        MemorySegment seg = this.sharedArena;
        if (seg == null) {
            seg = Arena.global().allocate((long) ARENA_HEADER_BYTES + (long) RING_FRAMES * (long) ARENA_SLAB_BYTES, 64L);
            this.sharedArena = seg;
        }
        for (int i = 0; i < RING_FRAMES; i++) {
            arenaDrained.set(i, 0L);
            ARENA_LONG_VH.setRelease(seg, (long) i * 8L, 0L);
        }
        return Long.toUnsignedString(seg.address()) + ":" + seg.byteSize();
    }

    private void markArenaSlotConsumed(int slot) {
        MemorySegment seg = this.sharedArena;
        if (seg == null || slot < 0 || slot >= RING_FRAMES) return;
        ARENA_LONG_VH.setRelease(seg, (long) slot * 8L, arenaDrained.incrementAndGet(slot));
    }

    private void markArenaConsumed(MemorySegment slice) {
        MemorySegment seg = this.sharedArena;
        if (seg == null || slice == null || !slice.isNative()) return;
        long slabBase = seg.address() + (long) ARENA_HEADER_BYTES;
        long addr = slice.address();
        long totalSlabs = (long) RING_FRAMES * (long) ARENA_SLAB_BYTES;
        if (Long.compareUnsigned(addr, slabBase) >= 0 && Long.compareUnsigned(addr - slabBase, totalSlabs) < 0) {
            int slot = (int) ((addr - slabBase) / (long) ARENA_SLAB_BYTES);
            markArenaSlotConsumed(slot);
        }
    }

    private void discardStreams(ConcurrentLinkedQueue<QueuedStream> q) {
        QueuedStream qs;
        while ((qs = q.poll()) != null) {
            markArenaConsumed(qs.segment());
        }
    }

    private void discardResources() {
        MemorySegment rec;
        while ((rec = pendingResources.poll()) != null) {
            markArenaConsumed(rec);
        }
    }

    /**
     * Validates a 16-byte {@code (slot, offset, len, reserved=0)} descriptor and returns a zero-copy native slice
     * of the shared {@code MRHI} arena, or {@code null} if invalid or out of bounds.
     */
    public MemorySegment resolveArenaSlice(byte[] payload, int offset, int length, int minBytes) {
        MemorySegment seg = this.sharedArena;
        if (seg == null || payload == null || length != ARENA_DESC_BYTES || offset < 0 || offset + length > payload.length) {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(payload, offset, length).order(ByteOrder.LITTLE_ENDIAN);
        long slot = Integer.toUnsignedLong(bb.getInt());
        long off = Integer.toUnsignedLong(bb.getInt());
        long len = Integer.toUnsignedLong(bb.getInt());
        int reserved = bb.getInt();
        if (reserved != 0 || slot >= RING_FRAMES || (off & 7L) != 0L || len < minBytes || off > ARENA_SLAB_BYTES || len > ARENA_SLAB_BYTES - off) {
            if (slot < RING_FRAMES) markArenaSlotConsumed((int) slot);
            return null;
        }
        return seg.asSlice((long) ARENA_HEADER_BYTES + slot * (long) ARENA_SLAB_BYTES + off, len);
    }

    /** Queues a {@code CMD_MRHI_RESOURCE} record (applying {@link #RES_CAMERA_OFFSET} immediately). */
    public void enqueueResourceCommand(byte[] record) {
        Objects.requireNonNull(record, "record");
        enqueueResourceSegment(MemorySegment.ofArray(record));
    }

    /** Queues a {@code CMD_MRHI_RESOURCE} {@link MemorySegment} (zero-copy when backed by the shared arena). */
    public void enqueueResourceSegment(MemorySegment record) {
        Objects.requireNonNull(record, "record");
        long rlen = record.byteSize();
        if (rlen >= 16L && rlen <= Integer.MAX_VALUE) {
            ByteBuffer bbAtmo = record.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
            int subAtmo = bbAtmo.getInt(0);
            if (subAtmo == RES_FAR_PLANE || subAtmo == RES_FOG_OVERRIDE || subAtmo == RES_CLOUD_RANGE) {
                java.util.function.Consumer<ByteBuffer> sink = this.atmosphereSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_CAMERA_CTRL || subAtmo == RES_DETACHED_CAMERA || subAtmo == RES_CAMERA_EXT) {
                java.util.function.Consumer<ByteBuffer> sink = this.cameraSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_WORLD_ITEMS || subAtmo == RES_WORLD_TEXT
                || subAtmo == RES_UI_ENTITY || subAtmo == RES_PLAYER_ARM) {
                java.util.function.Consumer<ByteBuffer> sink = this.worldRenderSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_ENTITY_POSE) {
                java.util.function.Consumer<ByteBuffer> sink = this.entityPoseSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_BANNER_CLOTH) {
                java.util.function.Consumer<ByteBuffer> sink = this.bannerClothSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_BLOCK_ENTITY_POSE) {
                java.util.function.Consumer<ByteBuffer> sink = this.blockEntityPoseSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_BLOCK_MIMIC || subAtmo == RES_BLOCK_MATERIALS || subAtmo == RES_BLOCK_MIMIC_CLEAR) {
                java.util.function.Consumer<ByteBuffer> sink = this.mimicSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_TERRAIN_SUBDIV) {
                java.util.function.Consumer<ByteBuffer> sink = this.terrainSubdivSink;
                if (sink != null) {
                    sink.accept(bbAtmo);
                }
                markArenaConsumed(record);
                return;
            }
            if (subAtmo == RES_REQUEST_OPAQUE_DEPTH) {
                if (rlen == REQUEST_OPAQUE_DEPTH_BYTES
                    && Integer.toUnsignedLong(bbAtmo.getInt(4)) == HANDLE_OPAQUE_DEPTH_COPY
                    && bbAtmo.getInt(8) == 1
                    && bbAtmo.getInt(12) == 0) {
                    requestOpaqueDepthCapture();
                }
                markArenaConsumed(record);
                return;
            }
        }
        if (rlen >= 24L && rlen <= Integer.MAX_VALUE) {
            ByteBuffer bb0 = record.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
            int sub = bb0.getInt(0);
            if (sub == RES_BLOODSTREAM_STATE) {
                java.util.function.Consumer<ByteBuffer> sink = this.bloodstreamStateSink;
                if (sink != null) {
                    sink.accept(bb0);
                }
                markArenaConsumed(record);
                return;
            }
            if (sub == RES_BLOODSTREAM_ZIP) {
                java.util.function.Consumer<ByteBuffer> sink = this.bloodstreamZipSink;
                if (sink != null) {
                    sink.accept(bb0);
                }
                markArenaConsumed(record);
                return;
            }
            if (sub == RES_CAPTURE_SCREENSHOT) {
                long seq = Integer.toUnsignedLong(bb0.getInt(4));
                pendingScreenshots.add(new ScreenshotReq(seq, bb0.getInt(8), bb0.getInt(12), bb0.getInt(16), bb0.getInt(20)));
                markArenaConsumed(record);
                return;
            }
            if (sub == RES_CAMERA_OFFSET && rlen >= 36L) {
                int fl = bb0.getInt(4);
                boolean active = (fl & 1) != 0;
                if (!active) {
                    cameraOffset = CameraOffset.NEUTRAL;
                } else {
                    float yaw = bb0.getFloat(8), pitch = bb0.getFloat(12), roll = bb0.getFloat(16);
                    float fov = bb0.getFloat(20), ox = bb0.getFloat(24), oy = bb0.getFloat(28), oz = bb0.getFloat(32);
                    if (Float.isFinite(yaw) && Float.isFinite(pitch) && Float.isFinite(roll)
                        && Float.isFinite(fov) && Float.isFinite(ox) && Float.isFinite(oy) && Float.isFinite(oz)) {
                        cameraOffset = new CameraOffset(true, (fl & 2) != 0, yaw, pitch, roll, fov, ox, oy, oz);
                    }
                }
                markArenaConsumed(record);
                return;
            }
        }
        pendingResources.add(record);
    }

    private static ByteBuffer directSlice(MemorySegment seg, int off, int len) {
        ByteBuffer slice = seg.asSlice(off, len).asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
        if (slice.isDirect()) return slice;
        ByteBuffer d = ByteBuffer.allocateDirect(len).order(ByteOrder.LITTLE_ENDIAN);
        d.put(slice).flip();
        return d;
    }

    private boolean drainResourceCommands(GpuDevice device, CommandEncoder encoder, HostCoreRuntime runtime) {
        boolean encoded = false;
        MemorySegment rec;
        while ((rec = pendingResources.poll()) != null) {
            try {
            if (rec.byteSize() < 16L || rec.byteSize() > Integer.MAX_VALUE) continue;
            int recLen = (int) rec.byteSize();
            ByteBuffer bb = rec.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
            int subop = bb.getInt();
            if (subop == RES_TERRAIN_BINDINGS) {
                applyTerrainBindingsPacket(bb, recLen);
                continue;
            }
            long handle = Integer.toUnsignedLong(bb.getInt());
            if (handle < FIRST_USER_HANDLE) continue;
            try {
                if (subop == RES_CREATE_MATERIAL_VFX && recLen >= 24) {
                    if (isReservedBuiltinPipeline(handle)) continue;
                    int flags = bb.getInt();
                    int pushBytes = bb.getInt();
                    int vlen = bb.getInt();
                    int flen = bb.getInt();
                    if (vlen < 20 || flen < 20 || vlen > recLen - 24 || flen > recLen - 24 - vlen) continue;
                    byte[] vspv = new byte[vlen];
                    byte[] fspv = new byte[flen];
                    bb.get(vspv).get(fspv);
                    var blend = RenderpearlBuiltinPipelines.mapBlendPreset(flags & 0xFF);
                    boolean depthWrite = (flags & (1 << 8)) != 0;
                    boolean doubleSided = (flags & (1 << 9)) != 0;
                    int cmpOrd = (flags >>> 16) & 0x7;
                    var cmp = com.mojang.renderpearl.api.pipeline.CompareOp.values()[cmpOrd];
                    CompiledRenderPipeline p = RenderpearlBuiltinPipelines.compileCustomVfx(
                        device, "marrow:mat_" + handle, mainLayout(), vspv, fspv, blend, cmp, depthWrite, doubleSided, pushBytes);
                    registerPipeline(handle, p);
                } else if (subop == RES_CREATE_POST_PASS && recLen >= 24) {
                    if (isReservedBuiltinPipeline(handle)) continue;
                    bb.getInt(); // priority (ordered by runtime emitter)
                    int flags = bb.getInt();
                    int pushBytes = bb.getInt();
                    int flen = bb.getInt();
                    if ((flags & ~POST_PASS_FLAGS_MASK) != 0) continue;
                    int extraLayout = (flags >>> 16) & 0xFF;
                    if (!RenderpearlBuiltinPipelines.isValidPostBindingLayout(extraLayout)) continue;
                    if (flen < 20 || flen > recLen - 24) continue;
                    byte[] fspv = new byte[flen];
                    bb.get(fspv);
                    var blend = RenderpearlBuiltinPipelines.mapBlendPreset(flags & 0xFF);
                    boolean readsDepth = (flags & (1 << 8)) != 0;
                    // Color-only layout avoids depth-attachment feedback hazards when sampling MAIN_DEPTH.
                    RenderPassLayout colorOnly = renderPassLayout(new GpuTextureView[] { mainColorView }, 1, null);
                    RenderpearlBuiltinPipelines.CompiledPostPass compiled = RenderpearlBuiltinPipelines.compilePostPass(
                        device, "marrow:post_" + handle, colorOnly, fspv, blend, pushBytes, readsDepth, extraLayout);
                    registerPipeline(handle, compiled.pipeline(), compiled.readsSceneColor());
                } else if (subop == RES_DESTROY_PIPELINE) {
                    destroyPipeline(handle);
                } else if (subop == RES_CREATE_BUFFER) {
                    int usage = bb.getInt();
                    long size = Integer.toUnsignedLong(bb.getInt());
                    if ((handle & NS_MASK) == NS_UBO) {
                        if (!isRingedUboHandle(handle) || (usage & GpuBuffer.USAGE_UNIFORM) == 0
                            || size == 0L || size > MAX_USER_UBO_BYTES) {
                            continue;
                        }
                        if (!ringedUbos.containsKey(handle) && ringedUbos.size() >= MAX_USER_UBOS) {
                            continue;
                        }
                        int aligned = (int) ((size + (USER_UBO_ALIGN_BYTES - 1L)) & ~(USER_UBO_ALIGN_BYTES - 1L));
                        destroyBuffer(handle);
                        RingedUbo u = new RingedUbo(handle, aligned);
                        final long uh = handle;
                        u.ring[0] = device.createBuffer(
                            () -> "marrow_ubo_" + uh + "_0",
                            GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                            aligned);
                        ringedUbos.put(handle, u);
                        u.markDirty(0, aligned);
                        dirtyUbos.add(u);
                        continue;
                    }
                    if (isBuiltinBuffer(handle) || size == 0L || size > 64L * 1024L * 1024L) continue;
                    int safeUsage = (usage & (GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_UNIFORM
                        | GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
                        | GpuBuffer.USAGE_INDIRECT_PARAMETERS))
                        | GpuBuffer.USAGE_COPY_DST;
                    registerBuffer(handle, device.createBuffer(() -> "marrow_buf_" + handle, safeUsage, size));
                } else if (subop == RES_WRITE_BUFFER) {
                    long off = Integer.toUnsignedLong(bb.getInt());
                    int len = bb.getInt();
                    RingedUbo ubo = ringedUbos.get(handle);
                    if (ubo != null) {
                        if (len <= 0 || len > recLen - 16 || off > ubo.alignedSize || len > ubo.alignedSize - off) continue;
                        int ioff = (int) off;
                        ByteBuffer src = rec.asSlice(16, len).asByteBuffer();
                        ubo.shadow.put(ioff, src, 0, len);
                        boolean wasDirty = ubo.dirty;
                        ubo.markDirty(ioff, len);
                        if (!wasDirty) {
                            dirtyUbos.add(ubo);
                        }
                        continue;
                    }
                    GpuBuffer dst = buffers.get(handle);
                    if (dst == null || len <= 0 || len > recLen - 16 || off > dst.size() || len > dst.size() - off) continue;
                    ByteBuffer d = directSlice(rec, 16, len);
                    encoder.writeToBuffer(new com.mojang.renderpearl.api.buffers.GpuBufferSlice(dst, off, len), d);
                    encoded = true;
                } else if (subop == RES_DESTROY_BUFFER) {
                    destroyBuffer(handle);
                } else if (subop == RES_CREATE_TEXTURE_RGBA8) {
                    if (isBuiltinTexture(handle)) continue;
                    int w = bb.getInt();
                    int h = bb.getInt();
                    if (w <= 0 || h <= 0 || w > 4096 || h > 4096) continue;
                    GpuTexture t = device.createTexture(
                        "marrow_tex_" + handle,
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                        GpuFormat.RGBA8_UNORM, w, h, 1, 1);
                    registerTexture(handle, t, device.createTextureView(t));
                } else if (subop == RES_WRITE_TEXTURE_ROWS) {
                    int y = bb.getInt();
                    int rows = bb.getInt();
                    GpuTexture t = textures.get(handle);
                    if (t == null || y < 0 || rows <= 0) continue;
                    int tw = t.getWidth(0), th = t.getHeight(0);
                    if (y > th || rows > th - y) continue;
                    long need = (long) tw * (long) rows * 4L;
                    if (need != (long) (recLen - 16)) continue;
                    ByteBuffer d = directSlice(rec, 16, (int) need);
                    encoder.writeToTexture(t, d, 0, 0, 0, y, tw, rows);
                    encoded = true;
                } else if (subop == RES_WRITE_TEXTURE_SUBRECT && recLen >= 24) {
                    int x = bb.getInt();
                    int y = bb.getInt();
                    int w = bb.getInt();
                    int rows = bb.getInt();
                    if (x < 0 || y < 0 || w <= 0 || rows <= 0) continue;
                    long need = (long) w * (long) rows * 4L;
                    if (need != (long) (recLen - 24)) continue;
                    GpuTexture t = textures.get(handle);
                    int tw;
                    int th;
                    if (t == null) {
                        if (handle != HANDLE_TEX_UI_ITEM) continue;
                        // Validate bounds before lazily allocating the 64 MiB 4096x4096 atlas.
                        tw = RenderpearlItemIconBaker.ATLAS_DIM;
                        th = RenderpearlItemIconBaker.ATLAS_DIM;
                        if (x > tw || w > tw - x || y > th || rows > th - y) continue;
                        t = iconBaker.ensureAtlas(device, encoder, this);
                    } else {
                        tw = t.getWidth(0);
                        th = t.getHeight(0);
                        if (x > tw || w > tw - x || y > th || rows > th - y) continue;
                    }
                    if (handle == HANDLE_TEX_UI_ITEM
                            && (x % RenderpearlItemIconBaker.CELL_PX) == 0
                            && (y % RenderpearlItemIconBaker.CELL_PX) == 0) {
                        int slot = (y / RenderpearlItemIconBaker.CELL_PX) * RenderpearlItemIconBaker.COLS
                            + (x / RenderpearlItemIconBaker.CELL_PX);
                        iconBaker.cancel(slot);
                    }
                    ByteBuffer d = directSlice(rec, 24, (int) need);
                    encoder.writeToTexture(t, d, 0, 0, x, y, w, rows);
                    encoded = true;
                } else if (subop == RES_BAKE_ITEM_ICON && recLen >= 24) {
                    if (handle == HANDLE_TEX_UI_ITEM) {
                        int slot = bb.getInt();
                        bb.getInt(); // reserved
                        long itemKey = bb.getLong();
                        iconBaker.enqueue(slot, itemKey);
                    }
                } else if (subop == RES_DESTROY_TEXTURE) {
                    destroyTexture(handle);
                }
            } catch (ShaderCompileException | RuntimeException ex) {
                if (runtime != null) {
                    runtime.diagnostics().warn("MRHI_RES_FAIL", "Failed CMD_MRHI_RESOURCE subop=" + subop + " handle=" + handle + ": " + ex.getMessage());
                }
            }
            } finally {
                markArenaConsumed(rec);
            }
        }
        if (!dirtyUbos.isEmpty() && flushDirtyUbos(device, encoder)) {
            encoded = true;
        }
        return encoded;
    }

    // Coalesces all queued writes per RingedUbo into one 4-byte-aligned (16-byte-aligned on frame rotation)
    // upload, rotating across 3 GPU buffers at most once per frame to prevent Vulkan/Metal WAR hazards
    // while keeping untouched bytes intact across partial writes.
    private boolean flushDirtyUbos(GpuDevice device, CommandEncoder encoder) {
        boolean encoded = false;
        for (int i = 0; i < dirtyUbos.size(); i++) {
            RingedUbo u = dirtyUbos.get(i);
            if (!u.dirty || ringedUbos.get(u.handle) != u) {
                continue;
            }
            boolean newEpoch = u.lastUploadEpoch != uboFrameEpoch;
            if (newEpoch && u.everUploaded) {
                u.slot = (u.slot + 1) % RING_FRAMES;
            }
            final int s = u.slot;
            if (u.ring[s] == null) {
                final long uh = u.handle;
                u.ring[s] = device.createBuffer(
                    () -> "marrow_ubo_" + uh + "_" + s,
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                    u.alignedSize);
            }
            int lo = newEpoch ? 0 : (u.dirtyMin & ~3);
            int hi = newEpoch ? u.alignedSize : Math.min(u.alignedSize, (u.dirtyMax + 3) & ~3);
            if (hi > lo) {
                u.shadow.position(lo).limit(hi);
                encoder.writeToBuffer(
                    new com.mojang.renderpearl.api.buffers.GpuBufferSlice(u.ring[s], lo, hi - lo),
                    u.shadow);
                u.shadow.clear();
                encoded = true;
            }
            u.lastUploadEpoch = uboFrameEpoch;
            u.everUploaded = true;
            u.dirty = false;
            u.dirtyMin = u.alignedSize;
            u.dirtyMax = 0;
        }
        dirtyUbos.clear();
        return encoded;
    }

    private void copyMainColorToSceneCopy(GpuDevice device, CommandEncoder encoder, GpuTextureView color, int w, int h) {
        GpuTexture src = color.texture();
        GpuFormat fmt = src.getFormat();
        if (sceneCopyTex == null || sceneCopyW != w || sceneCopyH != h || sceneCopyFmt != fmt) {
            if (sceneCopyView != null) { sceneCopyView.close(); sceneCopyView = null; }
            if (sceneCopyTex != null) { sceneCopyTex.close(); sceneCopyTex = null; }
            sceneCopyTex = device.createTexture(
                "marrow_scene_color_copy",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                fmt, w, h, 1, 1);
            sceneCopyView = device.createTextureView(sceneCopyTex);
            sceneCopyW = w; sceneCopyH = h; sceneCopyFmt = fmt;
        }
        encoder.copyTextureToTexture(src, sceneCopyTex, 0, 0, 0, 0, 0, w, h);
    }

    /** Arms pre-translucent opaque-depth capture for the current frame (called before {@code LevelRenderer.render}). */
    public void requestOpaqueDepthCapture() {
        opaqueDepthRequestedThisFrame = true;
        syncOpaqueDepthAccelFlag();
    }

    /** Returns {@code true} when this frame should capture {@code MAIN_DEPTH} before translucent rendering. */
    public boolean shouldCaptureOpaqueDepth() {
        return opaqueDepthRequestedThisFrame || opaqueDepthArmedFromPrevFrame;
    }

    /**
     * Installs a borrowed pre-translucent opaque depth view for the current frame (for example
     * native Bloodstream v2's {@code opaqueDepthView}), avoiding any extra allocation or copy.
     * Never closed by this bridge; cleared on frame end, next {@link #beginFrame()}, or {@link #resetOpaqueDepth()}.
     */
    public void setBorrowedOpaqueDepthView(GpuTextureView view) {
        this.borrowedOpaqueDepthView = view;
        if (view != null) {
            opaqueDepthCopyValid = false;
            releaseOpaqueDepthCopy();
        }
    }

    /**
     * Captures {@code mainTarget}'s depth texture before OIT translucents (caller must be outside
     * any active {@link com.mojang.renderpearl.api.commands.RenderPass}). No-op when not armed or
     * when a matching borrowed Bloodstream view is already installed.
     */
    public boolean captureOpaqueDepth(RenderTarget mainTarget, HostCoreRuntime runtime) {
        if (!shouldCaptureOpaqueDepth() || mainTarget == null) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        GpuTextureView depthView = mainTarget.getDepthTextureView();
        if (!canCaptureOpaqueDepth(device, depthView) || isMatchingDepthView(borrowedOpaqueDepthView, depthView)) {
            return false;
        }
        return captureOpaqueDepth(device, device.createCommandEncoder(), depthView, runtime);
    }

    /**
     * Captures {@code depthView} into the lazily allocated opaque-depth copy outside any active
     * {@link com.mojang.renderpearl.api.commands.RenderPass}. Returns {@code true} when copied.
     */
    public boolean captureOpaqueDepth(
        GpuDevice device, CommandEncoder encoder, GpuTextureView depthView, HostCoreRuntime runtime
    ) {
        if (!shouldCaptureOpaqueDepth() || encoder == null || !canCaptureOpaqueDepth(device, depthView)) {
            opaqueDepthCopyValid = false;
            return false;
        }
        if (isMatchingDepthView(borrowedOpaqueDepthView, depthView)) {
            opaqueDepthCopyValid = false;
            return false;
        }
        GpuTexture src = depthView.texture();
        GpuFormat fmt = src.getFormat();
        int w = src.getWidth(0);
        int h = src.getHeight(0);
        opaqueDepthCopyValid = false;
        try {
            if (opaqueDepthCopyTex == null || opaqueDepthCopyTex.isClosed()
                || opaqueDepthCopyView == null || opaqueDepthCopyView.isClosed()
                || opaqueDepthCopyW != w || opaqueDepthCopyH != h || opaqueDepthCopyFmt != fmt) {
                releaseOpaqueDepthCopy();
                GpuTexture tex = device.createTexture(
                    "marrow_opaque_depth_copy",
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    fmt, w, h, 1, 1);
                GpuTextureView view;
                try {
                    view = device.createTextureView(tex);
                } catch (RuntimeException ex) {
                    if (tex != null && !tex.isClosed()) tex.close();
                    throw ex;
                }
                opaqueDepthCopyTex = tex;
                opaqueDepthCopyView = view;
                opaqueDepthCopyW = w;
                opaqueDepthCopyH = h;
                opaqueDepthCopyFmt = fmt;
            }
            encoder.copyTextureToTexture(src, opaqueDepthCopyTex, 0, 0, 0, 0, 0, w, h);
            opaqueDepthCopyValid = true;
            return true;
        } catch (RuntimeException ex) {
            opaqueDepthCopyValid = false;
            releaseOpaqueDepthCopy();
            if (!warnedOpaqueDepthFail) {
                warnedOpaqueDepthFail = true;
                if (runtime != null) {
                    runtime.diagnostics().warn(
                        "MRHI_OPAQUE_DEPTH_FAIL",
                        "Failed to capture pre-translucent opaque depth; falling back to MAIN_DEPTH: " + ex.getMessage());
                }
            }
            return false;
        }
    }

    /**
     * Classic-transparency capture hook: returns {@code pass} unchanged when opaque-depth capture is
     * not armed or impossible; otherwise closes {@code pass}, copies {@code MAIN_DEPTH} outside any
     * render pass, reopens with {@code LOAD} on color and depth, and re-binds default uniforms plus
     * {@code WaterMaskSampler}.
     */
    public com.mojang.renderpearl.api.commands.RenderPass captureOpaqueDepthSplittingPass(
        com.mojang.renderpearl.api.commands.RenderPass pass,
        RenderTarget mainTarget,
        net.minecraft.client.renderer.LevelTargetBundle targets,
        GpuSampler nearestSampler,
        HostCoreRuntime runtime
    ) {
        if (!shouldCaptureOpaqueDepth() || pass == null || mainTarget == null) {
            return pass;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        GpuTextureView colorView = mainTarget.getColorTextureView();
        GpuTextureView depthView = mainTarget.getDepthTextureView();
        GpuTextureView waterMaskView = null;
        if (targets != null && targets.waterMask != null) {
            RenderTarget wm = targets.waterMask.get();
            if (wm != null) {
                waterMaskView = wm.getColorTextureView();
            }
        }
        return captureOpaqueDepthSplittingPass(
            device, pass, net.minecraft.client.renderer.RenderPassLayouts.COLOR_DEPTH,
            colorView, depthView, waterMaskView, nearestSampler,
            RenderSystem::bindDefaultUniforms, runtime);
    }

    com.mojang.renderpearl.api.commands.RenderPass captureOpaqueDepthSplittingPass(
        GpuDevice device,
        com.mojang.renderpearl.api.commands.RenderPass pass,
        RenderPassLayout layout,
        GpuTextureView colorView,
        GpuTextureView depthView,
        GpuTextureView waterMaskView,
        GpuSampler nearestSampler,
        java.util.function.Consumer<com.mojang.renderpearl.api.commands.RenderPass> bindDefaults,
        HostCoreRuntime runtime
    ) {
        if (!shouldCaptureOpaqueDepth() || pass == null || layout == null
            || colorView == null || colorView.isClosed()
            || layout.subpasses().size() != 1
            || !canCaptureOpaqueDepth(device, depthView)
            || isMatchingDepthView(borrowedOpaqueDepthView, depthView)) {
            return pass;
        }
        pass.close();
        CommandEncoder encoder = device.createCommandEncoder();
        captureOpaqueDepth(device, encoder, depthView, runtime);
        com.mojang.renderpearl.api.commands.RenderPass reopened = encoder.createRenderPass(
            DBG_MAIN_TRANSLUCENT,
            layout,
            colorView, Optional.empty(),
            depthView, OptionalDouble.empty());
        try {
            if (bindDefaults != null) {
                bindDefaults.accept(reopened);
            }
            if (waterMaskView != null && !waterMaskView.isClosed()
                && nearestSampler != null && !nearestSampler.isClosed()) {
                reopened.setUniform("WaterMaskSampler", waterMaskView, nearestSampler);
            }
        } catch (RuntimeException ex) {
            reopened.close();
            throw ex;
        }
        return reopened;
    }

    /** Clears, disarms, and releases the lazily allocated opaque-depth copy (resize, disconnect, world change, reset, close). */
    public void resetOpaqueDepth() {
        opaqueDepthRequestedThisFrame = false;
        opaqueDepthArmedFromPrevFrame = false;
        opaqueDepthUsedThisFrame = false;
        opaqueDepthCopyValid = false;
        borrowedOpaqueDepthView = null;
        releaseOpaqueDepthCopy();
        syncOpaqueDepthAccelFlag();
    }

    /** Returns the lazily allocated opaque-depth copy texture, or {@code null} when unused (for tests). */
    GpuTexture opaqueDepthCopyTexForTest() {
        return opaqueDepthCopyTex;
    }

    private void releaseOpaqueDepthCopy() {
        if (opaqueDepthCopyView != null) {
            if (!opaqueDepthCopyView.isClosed()) opaqueDepthCopyView.close();
            opaqueDepthCopyView = null;
        }
        if (opaqueDepthCopyTex != null) {
            if (!opaqueDepthCopyTex.isClosed()) opaqueDepthCopyTex.close();
            opaqueDepthCopyTex = null;
        }
        opaqueDepthCopyW = 0;
        opaqueDepthCopyH = 0;
        opaqueDepthCopyFmt = null;
        opaqueDepthCopyValid = false;
    }

    private void syncOpaqueDepthAccelFlag() {
        RenderAccelState.opaqueDepthCaptureArmed = shouldCaptureOpaqueDepth();
    }

    private static boolean canCaptureOpaqueDepth(GpuDevice device, GpuTextureView depthView) {
        if (device == null || depthView == null || depthView.isClosed()) {
            return false;
        }
        GpuTexture src = depthView.texture();
        if (src == null || src.isClosed()) {
            return false;
        }
        if ((src.usage() & GpuTexture.USAGE_COPY_SRC) == 0
            || src.getDepthOrLayers() != 1
            || src.getMipLevels() < 1) {
            return false;
        }
        GpuFormat fmt = src.getFormat();
        if (fmt == null || !fmt.hasDepthAspect() || fmt.hasStencilAspect()) {
            return false;
        }
        return src.getWidth(0) > 0 && src.getHeight(0) > 0;
    }

    private static boolean isMatchingDepthView(GpuTextureView candidate, GpuTextureView refDepth) {
        if (candidate == null || candidate.isClosed() || refDepth == null || refDepth.isClosed()) {
            return false;
        }
        GpuTexture ct = candidate.texture();
        GpuTexture rt = refDepth.texture();
        if (ct == null || ct.isClosed() || rt == null || rt.isClosed()) {
            return false;
        }
        if ((ct.usage() & GpuTexture.USAGE_TEXTURE_BINDING) == 0) {
            return false;
        }
        return ct.getFormat() == rt.getFormat()
            && ct.getWidth(0) == rt.getWidth(0)
            && ct.getHeight(0) == rt.getHeight(0);
    }

    private GpuTextureView resolveOpaqueDepthView() {
        if (activeDevice != null && !activeIsUi) {
            opaqueDepthUsedThisFrame = true;
        }
        GpuTextureView ref = mainDepthView;
        if (isMatchingDepthView(borrowedOpaqueDepthView, ref)) {
            return borrowedOpaqueDepthView;
        }
        if (opaqueDepthCopyValid && isMatchingDepthView(opaqueDepthCopyView, ref)) {
            return opaqueDepthCopyView;
        }
        if (ref != null && !ref.isClosed() && ref.texture() != null && !ref.texture().isClosed()) {
            return ref;
        }
        return null;
    }

    /**
     * Copies Minecraft's live {@link Camera} pose, FOV, view/view-projection matrices,
     * {@code partialTick}, and render distance into {@code rfs} with zero heap allocations.
     */
    public float syncCamera(Minecraft mc, RenderFrameSync rfs) {
        if (mc == null || rfs == null) return 0.0f;
        float pt = mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;
        rfs.setPartialTick(pt);
        if (mc.options != null) {
            rfs.setRenderDistanceBlocks(mc.options.getEffectiveRenderDistance() * 16.0f);
        }
        if (mc.level == null) {
            lastCamX = 0.0;
            lastCamY = 0.0;
            lastCamZ = 0.0;
            rfs.clearCamera();
            return pt;
        }
        if (mc.gameRenderer != null) {
            Camera cam = mc.gameRenderer.mainCamera();
            if (cam != null && cam.isInitialized()) {
                Vec3 pos = cam.position();
                lastCamX = pos.x;
                lastCamY = pos.y;
                lastCamZ = pos.z;
                rfs.setCamera(pos.x, pos.y, pos.z, cam.yRot(), cam.xRot());
                rfs.setFovDeg(cam.getFov());
                cam.getViewRotationMatrix(viewScratch).get(mat16Scratch);
                rfs.setModelView(mat16Scratch);
                cam.getViewRotationProjectionMatrix(viewProjScratch);
                CameraOffset co = this.cameraOffset;
                if (co.active()) {
                    if (co.rollDeg() != 0f || co.yawDeg() != 0f || co.pitchDeg() != 0f) {
                        // Rotate in clip/view space: match applyCameraOffset's post-rotation on viewRotationMatrix.
                        Matrix4f invView = new Matrix4f(viewScratch).transpose();
                        Matrix4f proj = new Matrix4f(viewProjScratch).mul(invView);
                        org.joml.Quaternionf q = new org.joml.Quaternionf(cam.rotation()).rotateYXZ(
                            (float) Math.toRadians(-co.yawDeg()),
                            (float) Math.toRadians(-co.pitchDeg()),
                            (float) Math.toRadians(co.rollDeg())).conjugate();
                        viewProjScratch.set(proj).mul(new Matrix4f().rotation(q));
                    }
                    if (co.fovScale() != 1.0f && co.fovScale() >= 0.3f && co.fovScale() <= 2.0f) {
                        float inv = 1.0f / co.fovScale();
                        viewProjScratch.scaleLocal(inv, inv, 1.0f);
                    }
                }
                float fovProjScale = Mc264CameraOps.computeProjScale(rfs.getFovDeg(), rfs.getFovScale());
                if (Float.floatToIntBits(fovProjScale) != Float.floatToIntBits(1.0f)) {
                    viewProjScratch.scaleLocal(fovProjScale, fovProjScale, 1.0f);
                }
                viewProjScratch.get(mat16Scratch);
                rfs.setViewProj(mat16Scratch);
            }
        }
        return pt;
    }

    /**
     * Advances the per-frame epoch for 3-frame ringed mod UBOs at the start of {@code GameRenderer.render}
     * so updates drained in {@link #flushPendingResources} and {@link #flushWorldPost} share one ring slot.
     */
    public void beginFrame() {
        uboFrameEpoch++;
        uboEpochAdvancedByBeginFrame = true;
        opaqueDepthArmedFromPrevFrame = opaqueDepthUsedThisFrame;
        opaqueDepthUsedThisFrame = false;
        opaqueDepthRequestedThisFrame = false;
        opaqueDepthCopyValid = false;
        borrowedOpaqueDepthView = null;
        if (!opaqueDepthArmedFromPrevFrame) {
            releaseOpaqueDepthCopy();
        }
        syncOpaqueDepthAccelFlag();
    }

    /**
     * Drains queued {@code CMD_MRHI_RESOURCE} commands (such as {@code on_frame_begin} streaming
     * texture/UBO writes) outside any render pass before {@code LevelRenderer.render} runs.
     * Defers {@link CommandEncoder#submit()} to {@code Minecraft.renderFrame()}.
     *
     * @return {@code true} if at least one GPU transfer was encoded.
     */
    public boolean flushPendingResources(Minecraft mc, HostCoreRuntime runtime) {
        if (mc == null) return false;
        if (pendingResources.isEmpty() && !needsTerrainDummies(TerrainShaderHooks.activePlan())) return false;
        GpuDevice device = RenderSystem.tryGetDevice();
        RenderTarget rt = mc.gameRenderer != null ? mc.gameRenderer.mainRenderTarget() : null;
        if (device == null || rt == null || rt.getColorTextureView() == null) {
            return false;
        }
        return flushPendingResources(device, rt.getColorTextureView(), rt.getDepthTextureView(), runtime);
    }

    /**
     * Drains queued {@code CMD_MRHI_RESOURCE} commands against explicit {@code color}/{@code depth}
     * views without submitting the encoder or replaying queued draw streams.
     */
    public boolean flushPendingResources(
        GpuDevice device, GpuTextureView color, GpuTextureView depth, HostCoreRuntime runtime
    ) {
        TerrainShaderHooks.Plan thPlan = TerrainShaderHooks.activePlan();
        boolean needDummies = needsTerrainDummies(thPlan);
        if ((pendingResources.isEmpty() && !needDummies) || device == null || color == null) return false;
        activeDevice = device;
        mainColorView = color;
        mainDepthView = depth;
        activeIsUi = false;
        try {
            CommandEncoder enc = device.createCommandEncoder();
            boolean encoded = false;
            if (!pendingResources.isEmpty()) {
                ensurePipelineFormats(color, depth);
                encoded |= drainResourceCommands(device, enc, runtime);
            }
            if (needDummies) {
                encoded |= ensureTerrainDummies(device, enc, thPlan);
            }
            return encoded;
        } finally {
            activeDevice = null;
            mainColorView = null;
            mainDepthView = null;
            activeIsUi = false;
        }
    }

    private static final class TerrainModBindings {
        final byte[] kind = new byte[TerrainShaderHooks.MAX_LOCAL_BINDINGS];
        final byte[] texFlags = new byte[TerrainShaderHooks.MAX_LOCAL_BINDINGS];
        final long[] handle = new long[TerrainShaderHooks.MAX_LOCAL_BINDINGS];

        boolean isEmpty() {
            for (int i = 0; i < kind.length; i++) {
                if (kind[i] != TerrainShaderHooks.BIND_NONE) return false;
            }
            return true;
        }
    }

    /** Returns the number of mods currently holding non-empty terrain-pass bindings (for tests). */
    int terrainBindingModCount() {
        return terrainBindings.size();
    }

    /** Returns the lazily allocated zeroed fallback terrain UBO, or {@code null} (for tests). */
    GpuBuffer dummyTerrainUboForTest() {
        return dummyTerrainUbo;
    }

    /** Returns the lazily allocated zeroed 1x1 fallback terrain texture view, or {@code null} (for tests). */
    GpuTextureView dummyTerrainTexViewForTest() {
        return dummyTerrainTexView;
    }

    private void applyTerrainBindingsPacket(ByteBuffer bb, int recLen) {
        if (recLen != TERRAIN_BINDINGS_BYTES) {
            return;
        }
        int flags = bb.getInt();
        long modKey = bb.getLong();
        if (flags == TERRAIN_BIND_FLAG_CLEAR_ALL) {
            terrainBindings.clear();
            return;
        }
        if (flags != 0 || modKey == 0L) {
            return;
        }
        byte[] kinds = new byte[TerrainShaderHooks.MAX_LOCAL_BINDINGS];
        byte[] tflags = new byte[TerrainShaderHooks.MAX_LOCAL_BINDINGS];
        long[] handles = new long[TerrainShaderHooks.MAX_LOCAL_BINDINGS];
        boolean any = false;
        for (int s = 0; s < TerrainShaderHooks.MAX_LOCAL_BINDINGS; s++) {
            int k = Byte.toUnsignedInt(bb.get());
            int tf = Byte.toUnsignedInt(bb.get());
            int reserved = Short.toUnsignedInt(bb.getShort());
            long h = Integer.toUnsignedLong(bb.getInt());
            if (reserved != 0) {
                return;
            }
            if (k == TerrainShaderHooks.BIND_NONE) {
                if (h != 0L || tf != 0) return;
            } else if (k == TerrainShaderHooks.BIND_TEXTURE) {
                if ((h & NS_MASK) != NS_TEXTURE || (h & ~NS_MASK) == 0L || (tf & ~TERRAIN_TEX_FLAG_MASK) != 0) {
                    return;
                }
                any = true;
            } else if (k == TerrainShaderHooks.BIND_UBO) {
                if (!isRingedUboHandle(h) || tf != 0) {
                    return;
                }
                any = true;
            } else {
                return;
            }
            kinds[s] = (byte) k;
            tflags[s] = (byte) tf;
            handles[s] = h;
        }
        if (!any) {
            terrainBindings.remove(modKey);
            return;
        }
        TerrainModBindings entry = terrainBindings.get(modKey);
        if (entry == null) {
            if (terrainBindings.size() >= MAX_TERRAIN_BINDING_MODS) {
                return;
            }
            entry = new TerrainModBindings();
            terrainBindings.put(modKey, entry);
        }
        System.arraycopy(kinds, 0, entry.kind, 0, kinds.length);
        System.arraycopy(tflags, 0, entry.texFlags, 0, tflags.length);
        System.arraycopy(handles, 0, entry.handle, 0, handles.length);
    }

    private void pruneTerrainBindingsForHandle(int kind, long handle) {
        if (terrainBindings.isEmpty()) {
            return;
        }
        var it = terrainBindings.long2ObjectEntrySet().iterator();
        while (it.hasNext()) {
            TerrainModBindings entry = it.next().getValue();
            boolean changed = false;
            for (int s = 0; s < entry.kind.length; s++) {
                if (entry.kind[s] == kind && entry.handle[s] == handle) {
                    entry.kind[s] = TerrainShaderHooks.BIND_NONE;
                    entry.texFlags[s] = 0;
                    entry.handle[s] = 0L;
                    changed = true;
                }
            }
            if (changed && entry.isEmpty()) {
                it.remove();
            }
        }
    }

    private boolean needsTerrainDummies(TerrainShaderHooks.Plan plan) {
        if (plan == null || plan.bindings().isEmpty()) {
            return false;
        }
        if (plan.hasUboBinding() && (dummyTerrainUbo == null || dummyTerrainUbo.isClosed())) {
            return true;
        }
        if (plan.hasTextureBinding() && (dummyTerrainTexView == null || dummyTerrainTexView.isClosed()
            || nearestSampler == null || linearSampler == null
            || nearestRepeatSampler == null || linearRepeatSampler == null)) {
            return true;
        }
        return false;
    }

    /**
     * Lazily allocates zeroed fallback GPU resources (64 KiB UBO and 1x1 RGBA8 zero texture) plus
     * built-in samplers for {@code plan}'s custom terrain bindings. Must be called outside any
     * active {@link com.mojang.renderpearl.api.commands.RenderPass}.
     *
     * @return {@code true} if at least one GPU transfer was encoded.
     */
    public boolean ensureTerrainDummies(GpuDevice device, CommandEncoder encoder, TerrainShaderHooks.Plan plan) {
        if (device == null || encoder == null || !needsTerrainDummies(plan)) {
            return false;
        }
        boolean encoded = false;
        if (plan.hasUboBinding() && (dummyTerrainUbo == null || dummyTerrainUbo.isClosed())) {
            dummyTerrainUbo = device.createBuffer(
                () -> "marrow_terrain_dummy_ubo",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                MAX_USER_UBO_BYTES
            );
            ByteBuffer zeros = ByteBuffer.allocateDirect(MAX_USER_UBO_BYTES);
            encoder.writeToBuffer(dummyTerrainUbo.slice(), zeros);
            encoded = true;
        }
        if (plan.hasTextureBinding()) {
            if (dummyTerrainTexView == null || dummyTerrainTexView.isClosed()) {
                if (dummyTerrainTex != null && !dummyTerrainTex.isClosed()) {
                    dummyTerrainTex.close();
                }
                dummyTerrainTex = device.createTexture(
                    "marrow_terrain_dummy_1x1",
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, 1, 1, 1, 1
                );
                ByteBuffer px = ByteBuffer.allocateDirect(4);
                encoder.writeToTexture(dummyTerrainTex, px, 0, 0, 0, 0, 1, 1);
                dummyTerrainTexView = device.createTextureView(dummyTerrainTex);
                encoded = true;
            }
            ensureBuiltinSamplers(device);
        }
        return encoded;
    }

    private void ensureBuiltinSamplers(GpuDevice device) {
        if (nearestSampler == null) {
            nearestSampler = device.createSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty()
            );
        }
        if (linearSampler == null) {
            linearSampler = device.createSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty()
            );
        }
        if (nearestRepeatSampler == null) {
            nearestRepeatSampler = device.createSampler(
                AddressMode.REPEAT, AddressMode.REPEAT,
                FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty()
            );
        }
        if (linearRepeatSampler == null) {
            linearRepeatSampler = device.createSampler(
                AddressMode.REPEAT, AddressMode.REPEAT,
                FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty()
            );
        }
    }

    private GpuSampler samplerForTerrainTexFlags(int texFlags) {
        boolean linear = (texFlags & TERRAIN_TEX_FLAG_LINEAR) != 0;
        boolean repeat = (texFlags & TERRAIN_TEX_FLAG_REPEAT) != 0;
        GpuSampler s;
        if (repeat) {
            s = linear ? linearRepeatSampler : nearestRepeatSampler;
        } else {
            s = linear ? linearSampler : nearestSampler;
        }
        return s != null ? s : nearestSampler;
    }

    /**
     * Binds all custom {@code set = 0} terrain-pass uniforms declared by {@code plan} onto
     * {@code pass}. Unbound, unready, mismatched, or closed handles safely fall back to the
     * zeroed dummy UBO or 1x1 zeroed RGBA8 texture. Zero-cost no-op when {@code plan} declares
     * no bindings.
     */
    public void bindTerrainUniforms(
        com.mojang.renderpearl.api.commands.RenderPass pass,
        TerrainShaderHooks.Plan plan
    ) {
        if (pass == null || plan == null) {
            return;
        }
        List<TerrainShaderHooks.GlobalBinding> list = plan.bindings();
        int n = list.size();
        if (n == 0) {
            return;
        }
        for (int i = 0; i < n; i++) {
            TerrainShaderHooks.GlobalBinding gb = list.get(i);
            TerrainModBindings mod = terrainBindings.isEmpty() ? null : terrainBindings.get(gb.modKey());
            int ls = gb.localSlot();
            if (gb.kind() == TerrainShaderHooks.BIND_UBO) {
                GpuBuffer buf = null;
                if (mod != null && mod.kind[ls] == TerrainShaderHooks.BIND_UBO) {
                    GpuBuffer cand = buffer(mod.handle[ls]);
                    if (cand != null && !cand.isClosed() && (cand.usage() & GpuBuffer.USAGE_UNIFORM) != 0) {
                        buf = cand;
                    }
                }
                if (buf == null && dummyTerrainUbo != null && !dummyTerrainUbo.isClosed()) {
                    buf = dummyTerrainUbo;
                }
                if (buf != null) {
                    pass.setUniform(gb.uniformName(), buf);
                }
            } else if (gb.kind() == TerrainShaderHooks.BIND_TEXTURE) {
                GpuTextureView view = null;
                GpuSampler samp = nearestSampler;
                if (mod != null && mod.kind[ls] == TerrainShaderHooks.BIND_TEXTURE) {
                    GpuTextureView cand = textureView(mod.handle[ls]);
                    if (cand != null && !cand.isClosed() && cand.texture() != null && !cand.texture().isClosed()) {
                        view = cand;
                        samp = samplerForTerrainTexFlags(mod.texFlags[ls]);
                    }
                }
                if (view == null && dummyTerrainTexView != null && !dummyTerrainTexView.isClosed()) {
                    view = dummyTerrainTexView;
                    samp = nearestSampler;
                }
                if (view != null && samp != null) {
                    pass.setUniform(gb.uniformName(), view, samp);
                }
            }
        }
    }

    /**
     * Resets per-frame world ring tracking so split {@link #flushWorldPost} calls share one ring slot, and takes
     * the matrices the world was drawn with so mod draws line up with it until {@link #endWorldPostFrame}.
     *
     * <p>{@code projection} already includes {@code bobHurt}, {@code bobView}, portal/nausea warp, and the
     * {@link CameraOffset} and {@code Gpu.set_fov} zoom, and {@code viewRotation} the {@link CameraOffset}
     * rotation, so none of these may be applied again. When either is {@code null}, {@link #syncCamera}'s
     * matrix is used.
     */
    void beginWorldPostFrame(Matrix4fc projection, Matrix4fc viewRotation) {
        hasWorldViewProj = projection != null && viewRotation != null
            && worldViewProj.set(projection).mul(viewRotation).isFinite();
        worldRingAdvancedThisFrame = false;
        sawLightsWriteThisFrame = false;
        if (uboEpochAdvancedByBeginFrame) {
            uboEpochAdvancedByBeginFrame = false;
            uboEpochReadyThisWorldPost = true;
        } else {
            uboEpochReadyThisWorldPost = false;
        }
    }

    /**
     * Finalizes per-frame opaque-depth capture tracking after {@link #flushWorldPost}: latches
     * capture for the next frame when a post pass bound {@link #HANDLE_OPAQUE_DEPTH_COPY}, or
     * disarms and frees the copy after a frame with no request.
     */
    void endWorldPostFrame() {
        hasWorldViewProj = false;
        opaqueDepthArmedFromPrevFrame = opaqueDepthUsedThisFrame;
        opaqueDepthRequestedThisFrame = false;
        opaqueDepthCopyValid = false;
        borrowedOpaqueDepthView = null;
        if (!opaqueDepthUsedThisFrame) {
            releaseOpaqueDepthCopy();
        }
        syncOpaqueDepthAccelFlag();
    }

    /**
     * Drains pending GPU resources and replays queued world {@code MRHI} streams in FIFO order,
     * stopping before the first {@code copySceneColor} ({@code post_pass}) stream so
     * {@code MRHI_RES_WORLD_ITEMS} and {@code MRHI_RES_WORLD_TEXT} can render before fullscreen
     * post-processing filters. Shares the frame's ring slot with the following {@link #flushWorldPost}.
     */
    public int flushWorldPrePost(Minecraft mc, HostCoreRuntime runtime) {
        return flushWorldPostInternal(mc, runtime, true);
    }

    /**
     * Replays all queued {@code MRHI} v1 streams against Minecraft's live {@code mainRenderTarget()}.
     * Performs zero GPU work when the queue is empty. Malformed streams are quarantined and logged
     * to {@code runtime.diagnostics()} without crashing the render loop.
     */
    public int flushWorldPost(Minecraft mc, HostCoreRuntime runtime) {
        return flushWorldPostInternal(mc, runtime, false);
    }

    private int flushWorldPostInternal(Minecraft mc, HostCoreRuntime runtime, boolean stopBeforeSceneCopy) {
        if (!stopBeforeSceneCopy && pendingStreams.isEmpty() && !sawLightsWriteThisFrame) {
            modLightsCount = 0;
        }
        if ((pendingStreams.isEmpty() && pendingResources.isEmpty()) || mc == null) return 0;
        if (stopBeforeSceneCopy && pendingResources.isEmpty()) {
            QueuedStream head = pendingStreams.peek();
            if (head != null && head.copySceneColor()) return 0;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        RenderTarget rt = mc.gameRenderer != null ? mc.gameRenderer.mainRenderTarget() : null;
        if (device == null || rt == null) {
            discardStreams(pendingStreams);
            if (!sawLightsWriteThisFrame) modLightsCount = 0;
            return 0;
        }
        GpuTextureView color = rt.getColorTextureView();
        if (color == null) {
            discardStreams(pendingStreams);
            if (!sawLightsWriteThisFrame) modLightsCount = 0;
            return 0;
        }
        syncWorldLightEnv(mc);
        syncWorldFog(mc);
        RenderFrameSync rfs = runtime != null ? runtime.renderFrameSync() : null;
        // Defer encoder.submit() to Minecraft.renderFrame() so world-post does not stall the GPU pipeline.
        return flushQueue(pendingStreams, device, color, rt.getDepthTextureView(), rt.width, rt.height, rfs, runtime, false, false, true, stopBeforeSceneCopy);
    }

    /**
     * Replays all queued {@code MRHI} v1 streams against explicit {@code color}/{@code depth} views
     * and submits the encoder. Intended for standalone headless {@link GpuDevice} verification
     * without booting a full client.
     */
    public int flushQueued(
        GpuDevice device,
        GpuTextureView color,
        GpuTextureView depth,
        int width,
        int height,
        RenderFrameSync rfs,
        HostCoreRuntime runtime
    ) {
        return flushQueued(device, color, depth, width, height, rfs, runtime, true);
    }

    /**
     * Replays all queued {@code MRHI} v1 streams against explicit {@code color}/{@code depth} views,
     * optionally calling {@link CommandEncoder#submit()} when {@code submit} is {@code true}.
     */
    public int flushQueued(
        GpuDevice device,
        GpuTextureView color,
        GpuTextureView depth,
        int width,
        int height,
        RenderFrameSync rfs,
        HostCoreRuntime runtime,
        boolean submit
    ) {
        return flushQueue(pendingStreams, device, color, depth, width, height, rfs, runtime, false, submit, false);
    }

    private int flushQueue(
        ConcurrentLinkedQueue<QueuedStream> queue,
        GpuDevice device, GpuTextureView color, GpuTextureView depth,
        int width, int height, RenderFrameSync rfs, HostCoreRuntime runtime,
        boolean isUi, boolean submit, boolean reuseWorldRing
    ) {
        return flushQueue(queue, device, color, depth, width, height, rfs, runtime, isUi, submit, reuseWorldRing, false);
    }

    private int flushQueue(
        ConcurrentLinkedQueue<QueuedStream> queue,
        GpuDevice device, GpuTextureView color, GpuTextureView depth,
        int width, int height, RenderFrameSync rfs, HostCoreRuntime runtime,
        boolean isUi, boolean submit, boolean reuseWorldRing, boolean stopBeforeSceneCopy
    ) {
        return flushQueue(queue, device, color, depth, width, height, rfs, runtime, isUi, false, submit, reuseWorldRing, stopBeforeSceneCopy);
    }

    private int flushQueue(
        ConcurrentLinkedQueue<QueuedStream> queue,
        GpuDevice device, GpuTextureView color, GpuTextureView depth,
        int width, int height, RenderFrameSync rfs, HostCoreRuntime runtime,
        boolean isUi, boolean isUiOverlay, boolean submit, boolean reuseWorldRing, boolean stopBeforeSceneCopy
    ) {
        if (queue.isEmpty() && pendingResources.isEmpty()) return 0;
        activeDevice = device;
        activeWidth = width;
        activeHeight = height;
        activeRuntime = runtime;
        mainColorView = color;
        mainDepthView = depth;
        activeIsUi = isUi;
        activeIsUiOverlay = isUi && isUiOverlay;
        int totalCmds = 0;
        try {
            ensurePipelineFormats(color, depth);
            if (!isUi && (!reuseWorldRing || !uboEpochReadyThisWorldPost)) {
                uboFrameEpoch++;
                if (reuseWorldRing) {
                    uboEpochReadyThisWorldPost = true;
                }
            }
            CommandEncoder encoder = device.createCommandEncoder();
            boolean resEncoded = false;
            if (!pendingResources.isEmpty()) {
                resEncoded = drainResourceCommands(device, encoder, runtime);
            }
            if (queue.isEmpty() || (stopBeforeSceneCopy && queue.peek() != null && queue.peek().copySceneColor())) {
                if (resEncoded && submit) encoder.submit();
                return 0;
            }
            if (isUi) {
                if (isUiOverlay) {
                    uiOverlayRingSlot = (uiOverlayRingSlot + 1) % RING_FRAMES;
                } else {
                    uiRingSlot = (uiRingSlot + 1) % RING_FRAMES;
                }
                ensureBuiltins(device, encoder);
            } else if (!reuseWorldRing || !worldRingAdvancedThisFrame) {
                ringSlot = (ringSlot + 1) % RING_FRAMES;
                worldRingAdvancedThisFrame = true;
                ensureBuiltins(device, encoder);
                writeFrameUbo(encoder, width, height, rfs);
                writeFogUbo(encoder, true);
            } else {
                ensureBuiltins(device, encoder);
            }
            boolean sawLightsWrite = !isUi && reuseWorldRing && sawLightsWriteThisFrame;
            QueuedStream qs;
            while (true) {
                if (stopBeforeSceneCopy) {
                    QueuedStream head = queue.peek();
                    if (head == null || head.copySceneColor()) break;
                }
                qs = queue.poll();
                if (qs == null) break;
                try {
                    if (!isUi && scanLightsUboWrite(qs.segment())) {
                        sawLightsWrite = true;
                        if (reuseWorldRing) {
                            sawLightsWriteThisFrame = true;
                        }
                        lightsSlotNonZero[ringSlot] = modLightsCount > 0;
                    } else if (!isUi && !sawLightsWrite && lightsSlotNonZero[ringSlot] && lightsUboRing[ringSlot] != null) {
                        // Clear stale light count when a frame submits 3D draws without a LIGHTS_UBO write.
                        zeroLightsHeader.clear();
                        encoder.writeToBuffer(lightsUboRing[ringSlot].slice(0L, 16L), zeroLightsHeader);
                        lightsSlotNonZero[ringSlot] = false;
                    }
                    int n = RenderpearlMrhiReplayer.replay(
                        qs.segment(), encoder, this, submit,
                        qs.copySceneColor() ? sceneCopyPolicy : null);
                    replayedStreams++;
                    replayedCommands += n;
                    totalCmds += n;
                } catch (RenderpearlMrhiReplayer.MrhiException ex) {
                    failedStreams++;
                    if (runtime != null) {
                        runtime.diagnostics().warn(
                            "MRHI_REPLAY_FAIL",
                            "Quarantined MRHI stream after " + ex.executedCount() + " cmds: " + ex.getMessage()
                        );
                    }
                } finally {
                    markArenaConsumed(qs.segment());
                }
            }
            if (!isUi && !stopBeforeSceneCopy && !sawLightsWrite) {
                modLightsCount = 0;
            }
            if (submit) {
                encoder.submit();
            }
        } finally {
            activeDevice = null;
            activeWidth = 0;
            activeHeight = 0;
            activeRuntime = null;
            mainColorView = null;
            mainDepthView = null;
            activeIsUi = false;
            activeIsUiOverlay = false;
        }
        return totalCmds;
    }

    private boolean scanLightsUboWrite(MemorySegment stream) {
        long cap = stream.byteSize();
        if (cap < RenderpearlMrhiReplayer.HEADER_BYTES) return false;
        if (stream.get(I32_LE, 0L) != RenderpearlMrhiReplayer.MRHI_MAGIC) return false;
        long total = Integer.toUnsignedLong(stream.get(I32_LE, 12L));
        if (total < RenderpearlMrhiReplayer.HEADER_BYTES || total > cap) return false;
        long cur = RenderpearlMrhiReplayer.HEADER_BYTES;
        boolean found = false;
        while (cur + RenderpearlMrhiReplayer.RECORD_HEADER_BYTES <= total) {
            int op = Short.toUnsignedInt(stream.get(I16_LE, cur));
            long plen = Integer.toUnsignedLong(stream.get(I32_LE, cur + 4L));
            long padded = (plen + 7L) & ~7L;
            long p = cur + RenderpearlMrhiReplayer.RECORD_HEADER_BYTES;
            if (padded > total - p) break;
            if (op == RenderpearlMrhiReplayer.CMD_WRITE_BUFFER && plen >= 40L) {
                long handle = stream.get(I64_LE, p);
                long off = stream.get(I64_LE, p + 8L);
                long dlen = plen - 24L;
                if (handle == HANDLE_LIGHTS_UBO && off == 0L && dlen >= 16L) {
                    long d = p + 24L;
                    int rawCnt = stream.get(I32_LE, d);
                    int maxByLen = (int) Math.min(MAX_MOD_LIGHTS, (dlen - 16L) / 32L);
                    int cnt = rawCnt < 0 ? 0 : Math.min(rawCnt, maxByLen);
                    for (int i = 0; i < cnt; i++) {
                        long lo = d + 16L + (long) i * 32L;
                        int wp = i * 3;
                        int wd = i * 5;
                        modLightsWorldPos[wp] = lastCamX + stream.get(F32_LE, lo);
                        modLightsWorldPos[wp + 1] = lastCamY + stream.get(F32_LE, lo + 4L);
                        modLightsWorldPos[wp + 2] = lastCamZ + stream.get(F32_LE, lo + 8L);
                        modLightsData[wd] = stream.get(F32_LE, lo + 12L);
                        modLightsData[wd + 1] = stream.get(F32_LE, lo + 16L);
                        modLightsData[wd + 2] = stream.get(F32_LE, lo + 20L);
                        modLightsData[wd + 3] = stream.get(F32_LE, lo + 24L);
                        modLightsData[wd + 4] = stream.get(F32_LE, lo + 28L);
                    }
                    modLightsCount = cnt;
                    found = true;
                }
            }
            cur = p + padded;
        }
        return found;
    }

    private void ensureBuiltins(GpuDevice device, CommandEncoder encoder) {
        if (frameUboRing[ringSlot] == null) {
            frameUboRing[ringSlot] = device.createBuffer(
                () -> "marrow_frame_ubo_" + ringSlot,
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                FRAME_UBO_BYTES
            );
        }
        if (lightsUboRing[ringSlot] == null) {
            lightsUboRing[ringSlot] = device.createBuffer(
                () -> "marrow_lights_ubo_" + ringSlot,
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                LIGHTS_UBO_BYTES
            );
            ByteBuffer z = ByteBuffer.allocateDirect(LIGHTS_UBO_BYTES);
            encoder.writeToBuffer(lightsUboRing[ringSlot].slice(), z);
        }
        if (fogUboRing[ringSlot] == null) {
            fogUboRing[ringSlot] = device.createBuffer(
                () -> "marrow_fog_ubo_" + ringSlot,
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                FOG_UBO_BYTES
            );
            if (activeIsUi) {
                writeFogUbo(encoder, false);
            }
        }
        if (bonesUbo == null) {
            bonesUbo = device.createBuffer(
                () -> "marrow_bones_ubo",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                BONES_UBO_BYTES
            );
            ByteBuffer id = ByteBuffer.allocateDirect(BONES_UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            for (int b = 0; b < 256; b++) {
                id.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f);
                id.putFloat(0f).putFloat(1f).putFloat(0f).putFloat(0f);
                id.putFloat(0f).putFloat(0f).putFloat(1f).putFloat(0f);
            }
            id.flip();
            encoder.writeToBuffer(bonesUbo.slice(), id);
        }
        if (whiteTex == null) {
            whiteTex = device.createTexture(
                "marrow_white_1x1",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM, 1, 1, 1, 1
            );
            ByteBuffer px = ByteBuffer.allocateDirect(4).putInt(0xFFFF_FFFF).flip();
            encoder.writeToTexture(whiteTex, px, 0, 0, 0, 0, 1, 1);
            whiteTexView = device.createTextureView(whiteTex);
        }
        ensureBuiltinSamplers(device);
    }

    private void ensurePipelineFormats(GpuTextureView color, GpuTextureView depth) {
        GpuFormat cf = color != null ? color.texture().getFormat() : null;
        GpuFormat df = depth != null ? depth.texture().getFormat() : null;
        if (cf != pipeColorFmt || df != pipeDepthFmt) {
            closeBuiltinPipelines();
            pipeColorFmt = cf;
            pipeDepthFmt = df;
        }
    }

    private void closeBuiltinPipelines() {
        if (pipeVfxAlpha != null) { pipeVfxAlpha.close(); pipeVfxAlpha = null; }
        if (pipeVfxAdditive != null) { pipeVfxAdditive.close(); pipeVfxAdditive = null; }
        if (pipeVfxXray != null) { pipeVfxXray.close(); pipeVfxXray = null; }
        if (pipeVfxDashAlpha != null) { pipeVfxDashAlpha.close(); pipeVfxDashAlpha = null; }
        if (pipeVfxDashAdditive != null) { pipeVfxDashAdditive.close(); pipeVfxDashAdditive = null; }
        if (pipeV32Opaque != null) { pipeV32Opaque.close(); pipeV32Opaque = null; }
        if (pipeV32Cutout != null) { pipeV32Cutout.close(); pipeV32Cutout = null; }
        if (pipeV32Translucent != null) { pipeV32Translucent.close(); pipeV32Translucent = null; }
        if (pipeDecalAlpha != null) { pipeDecalAlpha.close(); pipeDecalAlpha = null; }
        if (pipeUi48 != null) { pipeUi48.close(); pipeUi48 = null; }
        if (pipeLookGrade != null) { pipeLookGrade.close(); pipeLookGrade = null; }
    }

    private RenderPassLayout mainLayout() {
        return renderPassLayout(new GpuTextureView[] { mainColorView }, mainColorView != null ? 1 : 0, mainDepthView);
    }

    private void syncWorldLightEnv(Minecraft mc) {
        float skyDark = 0.0f;
        float amb = 0.0f;
        float nv = 0.0f;
        float br = 0.0f;
        if (mc != null && mc.gameRenderer != null && mc.gameRenderer.gameRenderState() != null) {
            net.minecraft.client.renderer.state.LightmapRenderState lm =
                mc.gameRenderer.gameRenderState().lightmapRenderState;
            if (lm != null) {
                if (Float.isFinite(lm.skyFactor)) {
                    skyDark = 1.0f - Math.max(0.0f, Math.min(1.0f, lm.skyFactor));
                }
                if (lm.ambientColor != null) {
                    float m = Math.max(lm.ambientColor.x(), Math.max(lm.ambientColor.y(), lm.ambientColor.z()));
                    if (Float.isFinite(m)) amb = Math.max(0.0f, Math.min(1.0f, m));
                }
                if (Float.isFinite(lm.nightVisionEffectIntensity)) {
                    nv = Math.max(0.0f, Math.min(1.0f, lm.nightVisionEffectIntensity));
                }
                if (Float.isFinite(lm.brightness)) {
                    br = Math.max(0.0f, Math.min(1.0f, lm.brightness));
                }
            }
        }
        if (mc != null && mc.level != null && mc.level.dimensionType() != null) {
            float da = mc.level.dimensionType().ambientLight();
            if (Float.isFinite(da) && da > amb) amb = Math.min(1.0f, da);
        }
        this.worldSkyDarken = skyDark;
        this.worldAmbientFloor = amb;
        this.worldNightVision = nv;
        this.worldBrightness = br;
    }

    private void syncWorldFog(Minecraft mc) {
        if (mc != null && mc.level != null && mc.gameRenderer != null && mc.gameRenderer.gameRenderState() != null) {
            net.minecraft.client.renderer.state.level.LevelRenderState lrs =
                mc.gameRenderer.gameRenderState().levelRenderState;
            if (lrs != null && lrs.cameraRenderState != null) {
                setWorldFog(lrs.cameraRenderState.fogData);
                return;
            }
        }
        clearWorldFog();
    }

    private void writeFogUbo(CommandEncoder encoder, boolean useActive) {
        fogUboScratch.clear();
        if (useActive && hasWorldFog) {
            fogUboScratch.putFloat(worldFogR).putFloat(worldFogG).putFloat(worldFogB).putFloat(worldFogA);
            fogUboScratch.putFloat(worldFogEnvStart).putFloat(worldFogEnvEnd)
                .putFloat(worldFogRdStart).putFloat(worldFogRdEnd);
        } else {
            fogUboScratch.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
            fogUboScratch.putFloat(Float.MAX_VALUE).putFloat(Float.MAX_VALUE)
                .putFloat(Float.MAX_VALUE).putFloat(Float.MAX_VALUE);
        }
        fogUboScratch.flip();
        encoder.writeToBuffer(fogUboRing[ringSlot].slice(), fogUboScratch);
    }

    private void writeFrameUbo(CommandEncoder encoder, int width, int height, RenderFrameSync rfs) {
        frameUboScratch.clear();
        if (rfs != null) {
            if (hasWorldViewProj) {
                worldViewProj.get(mat16Scratch);
            } else {
                rfs.copyViewProj(mat16Scratch, 0);
            }
            for (int i = 0; i < 16; i++) frameUboScratch.putFloat(mat16Scratch[i]);
            frameUboScratch.putFloat((float) rfs.getCamX());
            frameUboScratch.putFloat((float) rfs.getCamY());
            frameUboScratch.putFloat((float) rfs.getCamZ());
            frameUboScratch.putFloat(rfs.getEffectiveFovDeg());
            frameUboScratch.putFloat((float) width);
            frameUboScratch.putFloat((float) height);
            frameUboScratch.putFloat((float) ((System.nanoTime() - startNanos) * 1.0e-9));
            frameUboScratch.putFloat(rfs.getPartialTick());
            frameUboScratch.putFloat(rfs.getYaw());
            frameUboScratch.putFloat(rfs.getPitch());
            frameUboScratch.putFloat(rfs.getRenderDistanceBlocks());
            frameUboScratch.putFloat(0.0f);
        } else {
            viewProjScratch.identity().get(mat16Scratch);
            for (int i = 0; i < 16; i++) frameUboScratch.putFloat(mat16Scratch[i]);
            for (int i = 0; i < 4; i++) frameUboScratch.putFloat(0.0f);
            frameUboScratch.putFloat((float) width);
            frameUboScratch.putFloat((float) height);
            frameUboScratch.putFloat((float) ((System.nanoTime() - startNanos) * 1.0e-9));
            frameUboScratch.putFloat(0.0f);
            for (int i = 0; i < 4; i++) frameUboScratch.putFloat(0.0f);
        }
        // Base-prefix 16-byte world-light env lane (bytes 112..128; defaults to 0 = full daylight for v32 MESH_FLAG_WORLD_LIT).
        frameUboScratch.putFloat(worldSkyDarken);
        frameUboScratch.putFloat(worldAmbientFloor);
        frameUboScratch.putFloat(worldNightVision);
        frameUboScratch.putFloat(worldBrightness);
        // Additive 128-byte std140 unmodified vanilla atmosphere snapshot (bytes 128..256; matches Gpu.atmosphere_info()).
        // Existing 128-byte FrameUbo shaders remain 100% layout-compatible on Vulkan and Metal 3.
        if (hasAtmoSnapshot) {
            // 128..144: fogColor (r, g, b, a)
            frameUboScratch.putFloat(atmoFogR).putFloat(atmoFogG).putFloat(atmoFogB).putFloat(atmoFogA);
            // 144..160: skyColorSun (skyR, skyG, skyB, sunAngleRad)
            frameUboScratch.putFloat(atmoSkyR).putFloat(atmoSkyG).putFloat(atmoSkyB).putFloat(atmoSunAngle);
            // 160..176: sunriseColor (r, g, b, a)
            frameUboScratch.putFloat(atmoSrR).putFloat(atmoSrG).putFloat(atmoSrB).putFloat(atmoSrA);
            // 176..192: fogRanges (envStart, envEnd, rdStart, rdEnd)
            frameUboScratch.putFloat(atmoEnvStart).putFloat(atmoEnvEnd).putFloat(atmoRdStart).putFloat(atmoRdEnd);
            // 192..208: skyCloudRain (skyEnd, cloudEnd, cloudHeight, rainBrightness)
            frameUboScratch.putFloat(atmoSkyEnd).putFloat(atmoCloudEnd).putFloat(atmoCloudHeight).putFloat(atmoRainBrightness);
            // 208..224: depthFarTime (vanillaDepthFar, activeDepthFar, dayTime01, starBrightness)
            frameUboScratch.putFloat(atmoVanillaFar).putFloat(atmoActiveFar).putFloat(atmoDayTime01).putFloat(atmoStarBrightness);
            // 224..240: sunDirMoon (vanilla world-space unit sun vector (-sin, cos, 0), moonAngleRad)
            float sunX = -(float) Math.sin(atmoSunAngle);
            float sunY = (float) Math.cos(atmoSunAngle);
            frameUboScratch.putFloat(sunX).putFloat(sunY).putFloat(0.0f).putFloat(atmoMoonAngle);
            // 240..256: atmoMeta (cloudColorArgb, renderDist | (cloudRange << 16), fogType, atmoFlags)
            frameUboScratch.putInt(atmoCloudColorArgb);
            frameUboScratch.putInt((atmoRenderDist & 0xFFFF) | ((atmoCloudRange & 0xFFFF) << 16));
            frameUboScratch.putInt(atmoFogType);
            frameUboScratch.putInt(atmoFlags);
        } else {
            for (int i = 0; i < (FRAME_UBO_BYTES - FRAME_UBO_BASE_BYTES) / 4; i++) {
                frameUboScratch.putInt(0);
            }
        }
        frameUboScratch.flip();
        encoder.writeToBuffer(frameUboRing[ringSlot].slice(), frameUboScratch);
    }

    @Override
    public GpuBuffer buffer(long handle) {
        if (handle == HANDLE_FRAME_UBO) return frameUboRing[ringSlot];
        if (handle == HANDLE_LIGHTS_UBO) return lightsUboRing[ringSlot];
        if (handle == HANDLE_FOG_UBO) return fogUboRing[ringSlot];
        if (handle == HANDLE_BONES_UBO) return bonesUbo;
        if (handle == HANDLE_DYN_VBO) {
            if (activeIsUi) {
                if (activeIsUiOverlay) {
                    int s = uiOverlayRingSlot;
                    if (uiOverlayDynVboRing[s] == null && activeDevice != null) {
                        uiOverlayDynVboRing[s] = activeDevice.createBuffer(
                            () -> "marrow_ui_overlay_dyn_vbo_" + s,
                            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                            DYN_VBO_BYTES
                        );
                    }
                    return uiOverlayDynVboRing[s];
                }
                int s = uiRingSlot;
                if (uiDynVboRing[s] == null && activeDevice != null) {
                    uiDynVboRing[s] = activeDevice.createBuffer(
                        () -> "marrow_ui_dyn_vbo_" + s,
                        GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                        DYN_VBO_BYTES
                    );
                }
                return uiDynVboRing[s];
            }
            int s = ringSlot;
            if (dynVboRing[s] == null && activeDevice != null) {
                dynVboRing[s] = activeDevice.createBuffer(
                    () -> "marrow_dyn_vbo_" + s,
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                    DYN_VBO_BYTES
                );
            }
            return dynVboRing[s];
        }
        if (handle == HANDLE_DYN_INST_VBO) {
            int s = ringSlot;
            if (dynInstVboRing[s] == null && activeDevice != null) {
                dynInstVboRing[s] = activeDevice.createBuffer(
                    () -> "marrow_dyn_inst_vbo_" + s,
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                    DYN_INST_VBO_BYTES
                );
            }
            return dynInstVboRing[s];
        }
        if (handle == HANDLE_DYN_IBO) {
            if (dynIboRing[ringSlot] == null && activeDevice != null) {
                dynIboRing[ringSlot] = activeDevice.createBuffer(
                    () -> "marrow_dyn_ibo_" + ringSlot,
                    GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
                    DYN_IBO_BYTES
                );
            }
            return dynIboRing[ringSlot];
        }
        RingedUbo ubo = ringedUbos.get(handle);
        if (ubo != null) return ubo.ring[ubo.slot];
        return buffers.get(handle);
    }

    @Override
    public GpuTextureView textureView(long handle) {
        if (handle == HANDLE_MAIN_COLOR) return mainColorView;
        if (handle == HANDLE_MAIN_DEPTH) return mainDepthView;
        if (handle == HANDLE_TEX_WHITE) return whiteTexView;
        if (handle == HANDLE_SCENE_COLOR_COPY) return sceneCopyView;
        if (handle == HANDLE_OPAQUE_DEPTH_COPY) return resolveOpaqueDepthView();
        GpuTextureView v = views.get(handle);
        if (v == null && (handle == HANDLE_TEX_UI_FONT || handle == HANDLE_TEX_UI_KIT || handle == HANDLE_TEX_UI_ITEM || handle == HANDLE_TEX_UI_SPRITE)) {
            return whiteTexView;
        }
        return v;
    }

    /**
     * Resolves a live mod-uploaded {@code MRHI_NS_TEXTURE} ({@code 0x3000_0000 | tex_id}) view on
     * the render thread, draining pending resource uploads first. Never exposes reserved host
     * render-target handles.
     */
    GpuTextureView resolveModGpuTexView(Minecraft mc, HostCoreRuntime runtime, long mrhiHandle) {
        if ((mrhiHandle & 0xFFFF_FFFF_F000_0000L) != com.marrow.hostcore.HostQueryCodec.MRHI_NS_TEXTURE
            || (mrhiHandle & com.marrow.hostcore.HostQueryCodec.GPU_STREAM_MAX_HANDLE) == 0L) {
            return null;
        }
        if (!pendingResources.isEmpty() && mc != null) {
            flushPendingResources(mc, runtime);
        }
        return views.get(mrhiHandle);
    }

    /** Returns the built-in clamp-to-edge nearest or bilinear {@link GpuSampler} on the render thread. */
    GpuSampler resolveBuiltinSampler(boolean linear) {
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            return null;
        }
        ensureBuiltinSamplers(device);
        return linear ? linearSampler : nearestSampler;
    }

    /**
     * Blits a live mod-uploaded {@code MRHI_NS_TEXTURE} ({@code 0x3000_0000 | tex_id}) texture into
     * a vanilla {@link net.minecraft.client.gui.GuiGraphicsExtractor} (used by {@code MHP1}
     * {@code CMD_GPU_TEX} and {@code TOOLTIP_CMD_BLIT_GPU_TEX}). Never exposes reserved host
     * render-target handles. Silently returns {@code false} if the texture was destroyed or is not
     * yet uploaded.
     */
    public boolean blitGpuTex(
        Minecraft mc,
        HostCoreRuntime runtime,
        net.minecraft.client.gui.GuiGraphicsExtractor gge,
        long mrhiHandle,
        int x0,
        int y0,
        int x1,
        int y1,
        float u0,
        float v0,
        float u1,
        float v1,
        int argb,
        boolean linear
    ) {
        if (gge == null || x1 <= x0 || y1 <= y0 || (argb >>> 24) == 0) {
            return false;
        }
        if ((mrhiHandle & 0xFFFF_FFFF_F000_0000L) != com.marrow.hostcore.HostQueryCodec.MRHI_NS_TEXTURE
            || (mrhiHandle & com.marrow.hostcore.HostQueryCodec.GPU_STREAM_MAX_HANDLE) == 0L) {
            return false;
        }
        if (!pendingResources.isEmpty() && mc != null) {
            flushPendingResources(mc, runtime);
        }
        GpuTextureView view = views.get(mrhiHandle);
        if (view == null) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            return false;
        }
        ensureBuiltinSamplers(device);
        GpuSampler samp = linear ? linearSampler : nearestSampler;
        if (samp == null) {
            return false;
        }
        if (gge instanceof GuiGraphicsBlitAccess acc) {
            acc.marrow$innerBlit(
                net.minecraft.client.gui.GuiPipeline.TEXTURED, view, samp,
                x0, y0, x1, y1, u0, u1, v0, v1, argb
            );
            return true;
        }
        if (argb == 0xFFFF_FFFF) {
            gge.blit(view, samp, x0, y0, x1, y1, u0, u1, v0, v1);
            return true;
        }
        return false;
    }

    @Override
    public GpuSampler sampler(long handle) {
        if (handle == HANDLE_SAMPLER_NEAREST) return nearestSampler;
        if (handle == HANDLE_SAMPLER_LINEAR) return linearSampler;
        if (handle == HANDLE_SAMPLER_NEAREST_REPEAT) return nearestRepeatSampler;
        if (handle == HANDLE_SAMPLER_LINEAR_REPEAT) return linearRepeatSampler;
        return samplers.get(handle);
    }

    @Override
    public CompiledRenderPipeline pipeline(long handle) {
        if (activeDevice != null && mainColorView != null) {
            try {
                if (handle == HANDLE_PIPE_VFX_ALPHA) {
                    if (pipeVfxAlpha == null) {
                        pipeVfxAlpha = RenderpearlBuiltinPipelines.compileVfx(
                            activeDevice, "marrow:vfx_alpha", mainLayout(),
                            com.mojang.renderpearl.api.pipeline.BlendFunction.TRANSLUCENT, 0.0f, 0.0f);
                    }
                    return pipeVfxAlpha;
                }
                if (handle == HANDLE_PIPE_VFX_ADDITIVE) {
                    if (pipeVfxAdditive == null) {
                        pipeVfxAdditive = RenderpearlBuiltinPipelines.compileVfx(
                            activeDevice, "marrow:vfx_additive", mainLayout(),
                            com.mojang.renderpearl.api.pipeline.BlendFunction.ADDITIVE, 0.0f, 0.0f);
                    }
                    return pipeVfxAdditive;
                }
                if (handle == HANDLE_PIPE_VFX_XRAY) {
                    if (pipeVfxXray == null) {
                        pipeVfxXray = RenderpearlBuiltinPipelines.compileVfxXray(activeDevice, mainLayout());
                    }
                    return pipeVfxXray;
                }
                if (handle == HANDLE_PIPE_VFX_DASH_ALPHA) {
                    if (pipeVfxDashAlpha == null) {
                        pipeVfxDashAlpha = RenderpearlBuiltinPipelines.compileVfxDash(
                            activeDevice, "marrow:vfx_dash_alpha", mainLayout(),
                            com.mojang.renderpearl.api.pipeline.BlendFunction.TRANSLUCENT);
                    }
                    return pipeVfxDashAlpha;
                }
                if (handle == HANDLE_PIPE_VFX_DASH_ADDITIVE) {
                    if (pipeVfxDashAdditive == null) {
                        pipeVfxDashAdditive = RenderpearlBuiltinPipelines.compileVfxDash(
                            activeDevice, "marrow:vfx_dash_additive", mainLayout(),
                            com.mojang.renderpearl.api.pipeline.BlendFunction.ADDITIVE);
                    }
                    return pipeVfxDashAdditive;
                }
                if (handle == HANDLE_PIPE_V32_OPAQUE) {
                    if (pipeV32Opaque == null) {
                        pipeV32Opaque = RenderpearlBuiltinPipelines.compileV32Opaque(activeDevice, mainLayout());
                    }
                    return pipeV32Opaque;
                }
                if (handle == HANDLE_PIPE_V32_CUTOUT) {
                    if (pipeV32Cutout == null) {
                        pipeV32Cutout = RenderpearlBuiltinPipelines.compileV32Cutout(activeDevice, mainLayout());
                    }
                    return pipeV32Cutout;
                }
                if (handle == HANDLE_PIPE_V32_TRANSLUCENT) {
                    if (pipeV32Translucent == null) {
                        pipeV32Translucent = RenderpearlBuiltinPipelines.compileV32Translucent(activeDevice, mainLayout());
                    }
                    return pipeV32Translucent;
                }
                if (handle == HANDLE_PIPE_UI48) {
                    if (pipeUi48 == null) {
                        RenderPassLayout colorOnly = renderPassLayout(new GpuTextureView[] { mainColorView }, 1, null);
                        pipeUi48 = RenderpearlBuiltinPipelines.compileUi48(activeDevice, colorOnly);
                    }
                    return pipeUi48;
                }
                if (handle == HANDLE_PIPE_LOOK_GRADE) {
                    if (pipeLookGrade == null) {
                        RenderPassLayout colorOnly = renderPassLayout(new GpuTextureView[] { mainColorView }, 1, null);
                        pipeLookGrade = RenderpearlBuiltinPipelines.compileLookGrade(activeDevice, colorOnly);
                    }
                    return pipeLookGrade;
                }
                if (handle == HANDLE_PIPE_DECAL_ALPHA) {
                    if (pipeDecalAlpha == null) {
                        pipeDecalAlpha = RenderpearlBuiltinPipelines.compileVfx(
                            activeDevice, "marrow:decal_alpha", mainLayout(),
                            com.mojang.renderpearl.api.pipeline.BlendFunction.TRANSLUCENT, 1.0f, 1.0f);
                    }
                    return pipeDecalAlpha;
                }
            } catch (ShaderCompileException ex) {
                throw new RenderpearlMrhiReplayer.MrhiException("Built-in pipeline compile failed: " + ex.getMessage(), 0);
            }
        }
        return pipelines.get(handle);
    }

    @Override
    public String uniformName(int slot) {
        if (slot < 0 || slot >= MAX_UNIFORM_SLOTS) return null;
        return uniformNames[slot];
    }

    @Override
    public RenderPassLayout renderPassLayout(GpuTextureView[] colors, int colorCount, GpuTextureView depth) {
        int total = colorCount + (depth != null ? 1 : 0);
        if (total == 0) {
            throw new IllegalArgumentException("RenderPassLayout requires at least one attachment");
        }
        List<GpuFormat> key = new ArrayList<>(total);
        for (int i = 0; i < colorCount; i++) {
            key.add(colors[i].texture().getFormat());
        }
        if (depth != null) {
            key.add(depth.texture().getFormat());
        }
        RenderPassLayout cached = layoutCache.get(key);
        if (cached != null) return cached;
        GpuFormat first = key.get(0);
        GpuFormat[] rest = new GpuFormat[total - 1];
        for (int i = 1; i < total; i++) rest[i - 1] = key.get(i);
        RenderPassLayout created = RenderPassLayout.simple("marrow_mrhi_" + layoutCache.size(), first, rest);
        layoutCache.put(List.copyOf(key), created);
        return created;
    }

    /**
     * Closes and removes all mod-owned GPU resources and discards queued {@code MRHI} streams and
     * resource commands during a live pack swap. Must run on the render thread in lockstep with
     * the native runtime's MRHI queue reset.
     *
     * <p>Every discarded arena-backed stream or resource record advances its slab's
     * {@code host_drained_count} watermark so the shared 3-frame {@code MRHI} arena never stalls.
     * Preserves built-in pipelines, host-owned ring buffers ({@code FRAME_UBO}, {@code DYN_VBO},
     * {@code DYN_INST_VBO}, {@code DYN_IBO}, {@code LIGHTS_UBO}), built-in samplers, {@code TEX_WHITE},
     * {@code SCENE_COLOR_COPY}, {@code layoutCache}, pending {@code /screenshot} requests, the
     * shared {@code MRHI} arena binding, and the {@code ui48} font and kit atlases
     * ({@link #HANDLE_TEX_UI_FONT}, {@link #HANDLE_TEX_UI_KIT}, which {@link #registerTexture}
     * cleanly replaces and closes when the runtime re-uploads them). Closes
     * {@link #HANDLE_TEX_UI_SPRITE} and {@link #HANDLE_TEX_UI_ITEM}, resets the item-icon baker,
     * and drops {@code BONES_UBO} (lazily recreated as identity matrices) so outgoing pack sprites,
     * icons, and bone transforms never leak into the next pack.
     */
    public void resetUserResources() {
        discardStreams(pendingStreams);
        discardStreams(pendingUiStreams);
        discardStreams(pendingUiOverlayStreams);
        discardResources();
        for (CompiledRenderPipeline p : pipelines.values()) p.close();
        pipelines.clear();
        pipelinesWithoutSceneColor.clear();
        warnedSkippedPipelines.clear();
        GpuTextureView keepFontView = views.remove(HANDLE_TEX_UI_FONT);
        GpuTexture keepFontTex = textures.remove(HANDLE_TEX_UI_FONT);
        GpuTextureView keepKitView = views.remove(HANDLE_TEX_UI_KIT);
        GpuTexture keepKitTex = textures.remove(HANDLE_TEX_UI_KIT);
        for (GpuTextureView v : views.values()) v.close();
        views.clear();
        for (GpuTexture t : textures.values()) t.close();
        textures.clear();
        restorePreservedTexture(HANDLE_TEX_UI_FONT, keepFontTex, keepFontView);
        restorePreservedTexture(HANDLE_TEX_UI_KIT, keepKitTex, keepKitView);
        // Run after closing HANDLE_TEX_UI_ITEM so iconBaker drops its closed atlas reference.
        iconBaker.reset();
        for (GpuSampler s : samplers.values()) s.close();
        samplers.clear();
        terrainBindings.clear();
        dirtyUbos.clear();
        for (RingedUbo u : ringedUbos.values()) u.close();
        ringedUbos.clear();
        for (GpuBuffer b : buffers.values()) b.close();
        buffers.clear();
        if (bonesUbo != null) {
            bonesUbo.close();
            bonesUbo = null;
        }
        // Keep lightsSlotNonZero intact so the next 3D frame zeroes stale GPU LIGHTS_UBO headers.
        modLightsCount = 0;
        sawLightsWriteThisFrame = false;
        resetOpaqueDepth();
        warnedOpaqueDepthFail = false;
        cameraOffset = CameraOffset.NEUTRAL;
    }

    private void restorePreservedTexture(long handle, GpuTexture tex, GpuTextureView view) {
        if (tex != null && view != null && !tex.isClosed() && !view.isClosed()) {
            textures.put(handle, tex);
            views.put(handle, view);
        } else {
            if (view != null && !view.isClosed()) view.close();
            if (tex != null && !tex.isClosed()) tex.close();
        }
    }

    @Override
    public void close() {
        discardStreams(pendingStreams);
        discardStreams(pendingUiStreams);
        discardStreams(pendingUiOverlayStreams);
        discardResources();
        pendingScreenshots.clear();
        iconBaker.close();
        Mc264TooltipBridge.closePostGuiRenderer();
        mainColorView = null;
        mainDepthView = null;
        for (CompiledRenderPipeline p : pipelines.values()) p.close();
        pipelines.clear();
        pipelinesWithoutSceneColor.clear();
        warnedSkippedPipelines.clear();
        for (GpuTextureView v : views.values()) v.close();
        views.clear();
        for (GpuTexture t : textures.values()) t.close();
        textures.clear();
        for (GpuSampler s : samplers.values()) s.close();
        samplers.clear();
        dirtyUbos.clear();
        for (RingedUbo u : ringedUbos.values()) u.close();
        ringedUbos.clear();
        for (GpuBuffer b : buffers.values()) b.close();
        buffers.clear();
        closeBuiltinPipelines();
        pipeColorFmt = null;
        pipeDepthFmt = null;
        for (int i = 0; i < RING_FRAMES; i++) {
            if (frameUboRing[i] != null) { frameUboRing[i].close(); frameUboRing[i] = null; }
            if (dynVboRing[i] != null) { dynVboRing[i].close(); dynVboRing[i] = null; }
            if (uiDynVboRing[i] != null) { uiDynVboRing[i].close(); uiDynVboRing[i] = null; }
            if (uiOverlayDynVboRing[i] != null) { uiOverlayDynVboRing[i].close(); uiOverlayDynVboRing[i] = null; }
            if (dynInstVboRing[i] != null) { dynInstVboRing[i].close(); dynInstVboRing[i] = null; }
            if (dynIboRing[i] != null) { dynIboRing[i].close(); dynIboRing[i] = null; }
            if (lightsUboRing[i] != null) { lightsUboRing[i].close(); lightsUboRing[i] = null; }
            lightsSlotNonZero[i] = false;
            if (fogUboRing[i] != null) { fogUboRing[i].close(); fogUboRing[i] = null; }
        }
        modLightsCount = 0;
        if (bonesUbo != null) { bonesUbo.close(); bonesUbo = null; }
        if (sceneCopyView != null) { sceneCopyView.close(); sceneCopyView = null; }
        if (sceneCopyTex != null) { sceneCopyTex.close(); sceneCopyTex = null; }
        sceneCopyW = 0; sceneCopyH = 0; sceneCopyFmt = null;
        resetOpaqueDepth();
        warnedOpaqueDepthFail = false;
        cameraOffset = CameraOffset.NEUTRAL;
        terrainBindings.clear();
        if (dummyTerrainUbo != null) { dummyTerrainUbo.close(); dummyTerrainUbo = null; }
        if (dummyTerrainTexView != null) { dummyTerrainTexView.close(); dummyTerrainTexView = null; }
        if (dummyTerrainTex != null) { dummyTerrainTex.close(); dummyTerrainTex = null; }
        if (whiteTexView != null) { whiteTexView.close(); whiteTexView = null; }
        if (whiteTex != null) { whiteTex.close(); whiteTex = null; }
        if (nearestSampler != null) { nearestSampler.close(); nearestSampler = null; }
        if (linearSampler != null) { linearSampler.close(); linearSampler = null; }
        if (nearestRepeatSampler != null) { nearestRepeatSampler.close(); nearestRepeatSampler = null; }
        if (linearRepeatSampler != null) { linearRepeatSampler.close(); linearRepeatSampler = null; }
        worldRingAdvancedThisFrame = false;
        sawLightsWriteThisFrame = false;
        uboEpochAdvancedByBeginFrame = false;
        uboEpochReadyThisWorldPost = false;
        hasAtmoSnapshot = false;
        clearWorldFog();
        layoutCache.clear();
    }
}