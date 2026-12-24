package com.marrow.mc264;

import com.marrow.hostcore.DualSpscRing;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.RegionDesc;
import com.marrow.mc264.metal.MetalBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.ShaderCompileException;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Persistent, camera-relative, multi-draw-indirect distant-terrain LOD renderer for Minecraft
 * {@code 26.4.1} on {@code Renderpearl} (Vulkan and native Metal 3, zero OpenGL, zero reflection).
 *
 * <p>Stores 16-byte {@code LodVertex16} geometry in persistent {@code 64 MiB} {@link GpuBuffer}
 * heaps sub-allocated by vanilla {@link TlsfAllocator} ({@code alignSize = 16}) with a 3-frame
 * deferred-free ring and a configurable per-frame upload budget ({@code marrow.lod.upload_budget_mb},
 * default {@code 16 MiB}). Quads share a single lazily grown sequential {@code u32} index buffer.
 *
 * <p>Client-only: listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} and lazily
 * instantiated from {@link Mc264Adapter} only when a client mod holds {@code CAP_RENDER}.
 */
public final class Mc264LodRenderer implements AutoCloseable {
    /** Default persistent vertex heap size ({@code 64 MiB}). */
    public static final long DEFAULT_HEAP_BYTES = 64L * 1024L * 1024L;
    /** Minimum persistent vertex heap size when {@code marrow.lod.max_vram_mb} is below 64 MiB. */
    public static final long MIN_HEAP_BYTES = 16L * 1024L * 1024L;
    /** Sub-allocation alignment in bytes (matches {@code LodVertex16} stride). */
    public static final int ALLOC_ALIGN_BYTES = 16;
    /** Number of frames in flight for deferred frees and ringed per-frame GPU buffers. */
    public static final int FRAMES_IN_FLIGHT = 3;
    /** Per-vertex stride in bytes (slot 0, {@code RGBA32_UINT}). */
    public static final int VERTEX_STRIDE = 16;
    /** Per-region instance stride in bytes (slot 1, {@code stepRate = 1}). */
    public static final int INSTANCE_STRIDE = 32;
    /** {@code std140} byte size of the {@code MarrowLodFrame} UBO (binding 0). */
    public static final int FRAME_UBO_BYTES = 128;
    /** Fade threshold below which opaque regions use the 4x4 Bayer dithered pipeline. */
    public static final float OPAQUE_DITHER_THRESHOLD = 0.999f;

    /** Pipeline variants: 0..3 opaque (solid/dither x cull/double-sided), 4..5 translucent. */
    static final int VAR_OPAQUE_CULL = 0;
    static final int VAR_OPAQUE_DOUBLE = 1;
    static final int VAR_OPAQUE_DITHER_CULL = 2;
    static final int VAR_OPAQUE_DITHER_DOUBLE = 3;
    static final int VAR_TRANS_CULL = 4;
    static final int VAR_TRANS_DOUBLE = 5;
    static final int VARIANT_COUNT = 6;
    private static final int FORMAT_COUNT = 2;

    private static final String UNIFORM_FRAME = "MarrowLodFrame";
    private static final String UNIFORM_LIGHTMAP = "MarrowLodLightmap";
    private static final long MEM_QUERY_INTERVAL_NS = 250_000_000L;
    private static final int INITIAL_REGION_CAP = 256;
    private static final int INITIAL_QUAD_IBO_QUADS = 16_384;
    private static final int MAX_QUAD_IBO_QUADS = LodBridgeCodec.MAX_UPSERT_BYTES / LodBridgeCodec.QUAD_BYTES;
    private static final int MAX_COMMANDS_PER_FRAME = 65_536;
    private static final int INITIAL_POLL_SCRATCH_BYTES = 64 * 1024;
    private static final int INITIAL_INSTANCE_CAP = 256;
    private static final byte[] EMPTY_BYTES = new byte[0];

    private static final Supplier<String> DBG_OPAQUE = () -> "marrow:lod_opaque";
    private static final Supplier<String> DBG_TRANSLUCENT = () -> "marrow:lod_translucent";

    // Precompiled Vulkan 1.0 SPIR-V from host/src/mc264/shaders/lod_v16.{vert,frag},
    // compiled with `glslc --target-env=vulkan1.0 -O -Werror`, validated with `spirv-val`,
    // and verified for Metal 3.0 MSL translation with `spirv-cross`.
    private static final String LOD_V16_VERT_B64 = ""
        + "AwIjBwAAAQALAA0AvwEAAAAAAAARAAIAAQAAAAsABgABAAAAR0xTTC5zdGQuNDUwAAAAAA4AAwAAAAAAAQAAAA8ADgAAAAAABAAA"
        + "AG1haW4AAAAAbwAAAIUAAACLAAAApQAAACgBAAA2AQAAQQEAAE0BAABPAQAARwAEAG8AAAAeAAAAAAAAAEcABACFAAAAHgAAAAEA"
        + "AABHAAQAiwAAAB4AAAACAAAARwADAKMAAAACAAAASAAFAKMAAAAAAAAACwAAAAAAAABIAAUAowAAAAEAAAALAAAAAQAAAEgABQCj"
        + "AAAAAgAAAAsAAAADAAAASAAFAKMAAAADAAAACwAAAAQAAABHAAMAqAAAAAIAAABIAAQAqAAAAAAAAAAFAAAASAAFAKgAAAAAAAAA"
        + "BwAAABAAAABIAAUAqAAAAAAAAAAjAAAAAAAAAEgABQCoAAAAAQAAACMAAABAAAAASAAFAKgAAAACAAAAIwAAAFAAAABIAAUAqAAA"
        + "AAMAAAAjAAAAYAAAAEgABQCoAAAABAAAACMAAABwAAAARwAEAKoAAAAhAAAAAAAAAEcABACqAAAAIgAAAAAAAABHAAQAKAEAAB4A"
        + "AAAAAAAARwAEADYBAAAeAAAAAQAAAEcABABBAQAAHgAAAAIAAABHAAQATQEAAB4AAAADAAAARwADAE8BAAAOAAAARwAEAE8BAAAe"
        + "AAAABAAAABMAAgACAAAAIQADAAMAAAACAAAAFgADAAYAAAAgAAAAFwAEAAcAAAAGAAAAAgAAABcABAAJAAAABgAAAAMAAAAVAAQA"
        + "DgAAACAAAAAAAAAAKwAEAAYAAAAXAAAAAACAPysABAAOAAAAGAAAAAAAAAArAAQADgAAAB4AAAABAAAAKwAEAA4AAAAmAAAAAgAA"
        + "ACsABAAGAAAAKQAAAAAAAAAUAAIAKgAAACsABAAGAAAAMgAAAAAAgL8sAAYACQAAAFIAAAApAAAAFwAAACkAAAAVAAQAVgAAACAA"
        + "AAABAAAAKwAEAA4AAABaAAAA/wAAACsABABWAAAAXgAAAIAAAAArAAQAVgAAAGIAAAAAAQAAKwAEAAYAAABnAAAABAIBPBcABABt"
        + "AAAADgAAAAQAAAAgAAQAbgAAAAEAAABtAAAAOwAEAG4AAABvAAAAAQAAACAABABwAAAAAQAAAA4AAAArAAQADgAAAHMAAAD//wAA"
        + "KwAEAA4AAAB5AAAAEAAAABcABACDAAAABgAAAAQAAAAgAAQAhAAAAAEAAACDAAAAOwAEAIQAAACFAAAAAQAAACsABAAOAAAAhgAA"
        + "AAMAAAAgAAQAhwAAAAEAAAAGAAAAOwAEAG4AAACLAAAAAQAAABwABACiAAAABgAAAB4AAAAeAAYAowAAAIMAAAAGAAAAogAAAKIA"
        + "AAAgAAQApAAAAAMAAACjAAAAOwAEAKQAAAClAAAAAwAAACsABABWAAAApgAAAAAAAAAYAAQApwAAAIMAAAAEAAAAHgAHAKgAAACn"
        + "AAAAgwAAAIMAAACDAAAAgwAAACAABACpAAAAAgAAAKgAAAA7AAQAqQAAAKoAAAACAAAAIAAEAKsAAAACAAAApwAAACAABAC0AAAA"
        + "AwAAAIMAAAArAAQADgAAAL4AAAAYAAAAKwAEAA4AAADPAAAACAAAACsABAAGAAAA3gAAAIGAgDsrAAQADgAAAOMAAAAPAAAAKwAE"
        + "AA4AAADoAAAABAAAACsABAAGAAAA+AAAAImIiD0rAAQAVgAAABABAAADAAAAIAAEABEBAAACAAAABgAAADsABAC0AAAAKAEAAAMA"
        + "AAAgAAQANQEAAAMAAAAHAAAAOwAEADUBAAA2AQAAAwAAACsABAAGAAAAPAEAAAAAAD8sAAUABwAAAD0BAAA8AQAAPAEAACsABAAG"
        + "AAAAPwEAAAAAgD07AAQANQEAAEEBAAADAAAAIAAEAEwBAAADAAAABgAAADsABABMAQAATQEAAAMAAAA7AAQATAEAAE8BAAADAAAA"
        + "LAAFAAcAAAC+AQAAFwAAABcAAAA2AAUAAgAAAAQAAAAAAAAAAwAAAPgAAgAFAAAAQQAFAHAAAABxAAAAbwAAABgAAAA9AAQADgAA"
        + "AHIAAABxAAAAxwAFAA4AAAB0AAAAcgAAAHMAAABwAAQABgAAAHUAAAB0AAAAwgAFAA4AAAB6AAAAcgAAAHkAAADHAAUADgAAAHsA"
        + "AAB6AAAAcwAAAHAABAAGAAAAfAAAAHsAAABBAAUAcAAAAH4AAABvAAAAHgAAAD0ABAAOAAAAfwAAAH4AAADHAAUADgAAAIAAAAB/"
        + "AAAAcwAAAHAABAAGAAAAgQAAAIAAAABBAAUAhwAAAIgAAACFAAAAhgAAAD0ABAAGAAAAiQAAAIgAAABBAAUAcAAAAIwAAACLAAAA"
        + "GAAAAD0ABAAOAAAAjQAAAIwAAAB8AAQABgAAAI4AAACNAAAAQQAFAHAAAACQAAAAiwAAACYAAAA9AAQADgAAAJEAAACQAAAAfAAE"
        + "AAYAAACSAAAAkQAAAAwACAAGAAAAkwAAAAEAAAArAAAAkgAAACkAAAAXAAAAPQAEAIMAAACVAAAAhQAAAE8ACAAJAAAAlgAAAJUA"
        + "AACVAAAAAAAAAAEAAAACAAAAhQAFAAYAAACZAAAAdQAAAIkAAACFAAUABgAAAJwAAAB8AAAAjgAAAIUABQAGAAAAnwAAAIEAAACJ"
        + "AAAAUAAGAAkAAACgAAAAmQAAAJwAAACfAAAAgQAFAAkAAAChAAAAlgAAAKAAAABBAAUAqwAAAKwAAACqAAAApgAAAD0ABACnAAAA"
        + "rQAAAKwAAABRAAUABgAAAK8AAAChAAAAAAAAAFEABQAGAAAAsAAAAKEAAAABAAAAUQAFAAYAAACxAAAAoQAAAAIAAABQAAcAgwAA"
        + "ALIAAACvAAAAsAAAALEAAAAXAAAAkQAFAIMAAACzAAAArQAAALIAAABBAAUAtAAAALUAAAClAAAApgAAAD4AAwC1AAAAswAAAMIA"
        + "BQAOAAAAuQAAAH8AAAB5AAAAxwAFAA4AAABVAQAAuQAAAFoAAAB8AAQAVgAAAFYBAABVAQAArwAFACoAAABYAQAAVgEAAF4AAAD3"
        + "AAMAXAEAAAAAAAD6AAQAWAEAAFkBAABcAQAA+AACAFkBAACCAAUAVgAAAFsBAABWAQAAYgAAAPkAAgBcAQAA+AACAFwBAAD1AAcA"
        + "VgAAALgBAABWAQAABQAAAFsBAABZAQAAbwAEAAYAAABeAQAAuAEAAIUABQAGAAAAXwEAAF4BAABnAAAADAAIAAYAAABgAQAAAQAA"
        + "ACsAAABfAQAAMgAAABcAAADCAAUADgAAAL8AAAB/AAAAvgAAAMcABQAOAAAAZQEAAL8AAABaAAAAfAAEAFYAAABmAQAAZQEAAK8A"
        + "BQAqAAAAaAEAAGYBAABeAAAA9wADAGwBAAAAAAAA+gAEAGgBAABpAQAAbAEAAPgAAgBpAQAAggAFAFYAAABrAQAAZgEAAGIAAAD5"
        + "AAIAbAEAAPgAAgBsAQAA9QAHAFYAAAC5AQAAZgEAAFwBAABrAQAAaQEAAG8ABAAGAAAAbgEAALkBAACFAAUABgAAAG8BAABuAQAA"
        + "ZwAAAAwACAAGAAAAcAEAAAEAAAArAAAAbwEAADIAAAAXAAAADAAGAAYAAAB6AQAAAQAAAAQAAABgAQAAgwAFAAYAAAB7AQAAFwAA"
        + "AHoBAAAMAAYABgAAAH4BAAABAAAABAAAAHABAACDAAUABgAAAH8BAAB7AQAAfgEAAFAABgAJAAAAggEAAGABAABwAQAAfwEAALgA"
        + "BQAqAAAAhQEAAH8BAAApAAAA9wADAJsBAAAAAAAA+gAEAIUBAACGAQAAmwEAAPgAAgCGAQAAvgAFACoAAACJAQAAYAEAACkAAACp"
        + "AAYABgAAAIoBAACJAQAAFwAAADIAAAC+AAUAKgAAAI0BAABwAQAAKQAAAKkABgAGAAAAjgEAAI0BAAAXAAAAMgAAAFAABQAHAAAA"
        + "jwEAAIoBAACOAQAATwAHAAcAAACRAQAAggEAAIIBAAABAAAAAAAAAAwABgAHAAAAkgEAAAEAAAAEAAAAkQEAAIMABQAHAAAAlAEA"
        + "AL4BAACSAQAAhQAFAAcAAACWAQAAlAEAAI8BAABRAAUABgAAAJgBAACWAQAAAAAAAFIABgAJAAAArwEAAJgBAACCAQAAAAAAAFEA"
        + "BQAGAAAAmgEAAJYBAAABAAAAUgAGAAkAAACxAQAAmgEAAK8BAAABAAAA+QACAJsBAAD4AAIAmwEAAPUABwAJAAAAugEAAIIBAABs"
        + "AQAAsQEAAIYBAACUAAUABgAAAJ4BAAC6AQAAugEAALoABQAqAAAAoAEAAJ4BAAApAAAA9wADAKcBAAAAAAAA+gAEAKABAAChAQAA"
        + "pgEAAPgAAgChAQAADAAGAAYAAACkAQAAAQAAACAAAACeAQAAjgAFAAkAAAClAQAAugEAAKQBAAD5AAIApwEAAPgAAgCmAQAA+QAC"
        + "AKcBAAD4AAIApwEAAPUABwAJAAAAuwEAAKUBAAChAQAAUgAAAKYBAABBAAUAcAAAAMkAAABvAAAAJgAAAD0ABAAOAAAAygAAAMkA"
        + "AADHAAUADgAAAMsAAADKAAAAWgAAAHAABAAGAAAAzAAAAMsAAADCAAUADgAAANAAAADKAAAAzwAAAMcABQAOAAAA0QAAANAAAABa"
        + "AAAAcAAEAAYAAADSAAAA0QAAAMIABQAOAAAA1QAAAMoAAAB5AAAAxwAFAA4AAADWAAAA1QAAAFoAAABwAAQABgAAANcAAADWAAAA"
        + "wgAFAA4AAADaAAAAygAAAL4AAADHAAUADgAAANsAAADaAAAAWgAAAHAABAAGAAAA3AAAANsAAABQAAcAgwAAAN0AAADMAAAA0gAA"
        + "ANcAAADcAAAAjgAFAIMAAADfAAAA3QAAAN4AAABBAAUAcAAAAOEAAABvAAAAhgAAAD0ABAAOAAAA4gAAAOEAAADHAAUADgAAAOQA"
        + "AADiAAAA4wAAAMIABQAOAAAA6QAAAOIAAADoAAAAxwAFAA4AAADqAAAA6QAAAOMAAADCAAUADgAAAO4AAADiAAAAzwAAAMcABQAO"
        + "AAAA7wAAAO4AAABaAAAAcAAEAAYAAADwAAAA7wAAAIUABQAGAAAA8QAAAPAAAADeAAAAwgAFAA4AAAD1AAAA4gAAAHkAAADHAAUA"
        + "DgAAAPYAAAD1AAAA4wAAAHAABAAGAAAA9wAAAPYAAACFAAUABgAAAPkAAAD3AAAA+AAAAMIABQAOAAAA/QAAAOIAAAC+AAAAxwAF"
        + "AA4AAAABAQAA/QAAAB4AAACqAAUAKgAAAAIBAAABAQAAGAAAAPcAAwAEAQAAAAAAAPoABAACAQAAAwEAAAQBAAD4AAIAAwEAAIUA"
        + "BQAJAAAACAEAALsBAAC7AQAAUQAFAAYAAAALAQAAuwEAAAEAAAC+AAUAKgAAAAwBAAALAQAAKQAAAPcAAwAPAQAAAAAAAPoABAAM"
        + "AQAADgEAABQBAAD4AAIADgEAAEEABgARAQAAEgEAAKoAAAAQAQAAGAAAAD0ABAAGAAAAEwEAABIBAAD5AAIADwEAAPgAAgAUAQAA"
        + "QQAGABEBAAAVAQAAqgAAABABAAAeAAAAPQAEAAYAAAAWAQAAFQEAAPkAAgAPAQAA+AACAA8BAAD1AAcABgAAALwBAAATAQAADgEA"
        + "ABYBAAAUAQAAUQAFAAYAAAAZAQAACAEAAAEAAACFAAUABgAAABsBAAAZAQAAvAEAAFEABQAGAAAAHQEAAAgBAAACAAAAQQAGABEB"
        + "AAAeAQAAqgAAABABAAAmAAAAPQAEAAYAAAAfAQAAHgEAAIUABQAGAAAAIAEAAB0BAAAfAQAAgQAFAAYAAAAhAQAAGwEAACABAABR"
        + "AAUABgAAACMBAAAIAQAAAAAAAEEABgARAQAAJAEAAKoAAAAQAQAAhgAAAD0ABAAGAAAAJQEAACQBAACFAAUABgAAACYBAAAjAQAA"
        + "JQEAAIEABQAGAAAAJwEAACEBAAAmAQAA+QACAAQBAAD4AAIABAEAAPUABwAGAAAAvQEAABcAAACnAQAAJwEAAA8BAABPAAgACQAA"
        + "ACoBAADfAAAA3wAAAAAAAAABAAAAAgAAAIUABQAGAAAALQEAAL0BAADxAAAAjgAFAAkAAAAuAQAAKgEAAC0BAABRAAUABgAAADAB"
        + "AADfAAAAAwAAAFEABQAGAAAAMQEAAC4BAAAAAAAAUQAFAAYAAAAyAQAALgEAAAEAAABRAAUABgAAADMBAAAuAQAAAgAAAFAABwCD"
        + "AAAANAEAADEBAAAyAQAAMwEAADABAAA+AAMAKAEAADQBAABwAAQABgAAADgBAADkAAAAcAAEAAYAAAA6AQAA6gAAAFAABQAHAAAA"
        + "OwEAADgBAAA6AQAAgQAFAAcAAAA+AQAAOwEAAD0BAACOAAUABwAAAEABAAA+AQAAPwEAAD4AAwA2AQAAQAEAAAwABgAGAAAAQwEA"
        + "AAEAAABCAAAAoQAAAE8ABwAHAAAARQEAAKEAAAChAAAAAAAAAAIAAAAMAAYABgAAAEYBAAABAAAAQgAAAEUBAAAMAAYABgAAAEkB"
        + "AAABAAAABAAAALAAAAAMAAcABgAAAEoBAAABAAAAKAAAAEYBAABJAQAAUAAFAAcAAABLAQAAQwEAAEoBAAA+AAMAQQEAAEsBAAA+"
        + "AAMATQEAAPkAAAA+AAMATwEAAJMAAAD9AAEAOAABAA==";
    private static final String LOD_V16_FRAG_B64 = ""
        + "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"
        + "AwBeAAAAmwAAAPgAAgCbAAAAvAAFABAAAACeAAAAYAAAAGQAAAD3AAMAoAAAAAAAAAD6AAQAngAAAJ8AAACgAAAA+AACAJ8AAAD5"
        + "AAIArQAAAPgAAgCgAAAAvgAFABAAAACjAAAAYAAAAGgAAAD3AAMApQAAAAAAAAD6AAQAowAAAKQAAAClAAAA+AACAKQAAAD5AAIA"
        + "rQAAAPgAAgClAAAAgwAFAAYAAACoAAAAYAAAAGQAAACDAAUABgAAAKsAAABoAAAAZAAAAIgABQAGAAAArAAAAKgAAACrAAAA+QAC"
        + "AK0AAAD4AAIArQAAAPUACQAGAAAAxwAAABQAAACfAAAAGwAAAKQAAACsAAAApQAAAEEABQAsAAAAbAAAAFYAAABmAAAAPQAEAAYA"
        + "AABtAAAAbAAAAEEABgBiAAAAcAAAAFoAAABcAAAAbwAAAD0ABAAGAAAAcQAAAHAAAABBAAYAYgAAAHMAAABaAAAAXAAAACsAAAA9"
        + "AAQABgAAAHQAAABzAAAA9wADAMUAAAAAAAAA+wADAF4AAACzAAAA+AACALMAAAC8AAUAEAAAALYAAABtAAAAcQAAAPcAAwC4AAAA"
        + "AAAAAPoABAC2AAAAtwAAALgAAAD4AAIAtwAAAPkAAgDFAAAA+AACALgAAAC+AAUAEAAAALsAAABtAAAAdAAAAPcAAwC9AAAAAAAA"
        + "APoABAC7AAAAvAAAAL0AAAD4AAIAvAAAAPkAAgDFAAAA+AACAL0AAACDAAUABgAAAMAAAABtAAAAcQAAAIMABQAGAAAAwwAAAHQA"
        + "AABxAAAAiAAFAAYAAADEAAAAwAAAAMMAAAD5AAIAxQAAAPgAAgDFAAAA9QAJAAYAAADIAAAAFAAAALcAAAAbAAAAvAAAAMQAAAC9"
        + "AAAADAAHAAYAAAB5AAAAAQAAACgAAADHAAAAyAAAAEEABQB9AAAAfgAAAFoAAAB8AAAAPQAEACcAAAB/AAAAfgAAAE8ACAA9AAAA"
        + "gAAAAH8AAAB/AAAAAAAAAAEAAAACAAAAQQAGAGIAAACCAAAAWgAAAHwAAAArAAAAPQAEAAYAAACDAAAAggAAAIUABQAGAAAAhAAA"
        + "AHkAAACDAAAAUAAGAD0AAACFAAAAhAAAAIQAAACEAAAADAAIAD0AAACGAAAAAQAAAC4AAABUAAAAgAAAAIUAAABRAAUABgAAAIsA"
        + "AACGAAAAAAAAAFEABQAGAAAAjAAAAIYAAAABAAAAUQAFAAYAAACNAAAAhgAAAAIAAABQAAcAJwAAAI4AAACLAAAAjAAAAI0AAAAx"
        + "AAAAPgADAIgAAACOAAAA/QABADgAAQA=";
    private static final String LOD_V16_DITHER_FRAG_B64 = ""
        + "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"
        + "AABeAAAAuAAFABcAAABhAAAAXwAAAGAAAAD3AAMAYwAAAAAAAAD6AAQAYQAAAGIAAABjAAAA+AACAGIAAAA9AAQAZQAAAGkAAABn"
        + "AAAATwAHAGgAAABqAAAAaQAAAGkAAAAAAAAAAQAAAG4ABAAPAAAAawAAAGoAAABRAAUADgAAAN4AAABrAAAAAAAAAMcABQAOAAAA"
        + "3wAAAN4AAAAzAAAAUQAFAA4AAADhAAAAawAAAAEAAADHAAUADgAAAOIAAADhAAAAMwAAAMQABQAOAAAA5AAAAOIAAAA8AAAAxQAF"
        + "AA4AAADmAAAA5AAAAN8AAAA+AAMA2gAAAFAAAABBAAUALQAAAOgAAADaAAAA5gAAAD0ABAAOAAAA6QAAAOgAAABvAAQABgAAAOoA"
        + "AADpAAAAgQAFAAYAAADrAAAA6gAAAFcAAACFAAUABgAAAOwAAADrAAAAWQAAALwABQAXAAAAbgAAAF8AAADsAAAA+QACAGMAAAD4"
        + "AAIAYwAAAPUABwAXAAAAbwAAAGEAAAAFAAAAbgAAAGIAAAD3AAMAcQAAAAAAAAD6AAQAbwAAAHAAAABxAAAA+AACAHAAAAD8AAEA"
        + "+AACAHEAAABBAAUAXQAAAHYAAAB0AAAAdQAAAD0ABAAGAAAAdwAAAHYAAAA9AAQAaAAAAHwAAAB7AAAADAAIAGgAAACBAAAAAQAA"
        + "ACsAAAB8AAAAfgAAAIAAAAA9AAQAhgAAAIkAAACIAAAAVwAFAGUAAACLAAAAiQAAAIEAAABPAAgAggAAAIwAAACLAAAAiwAAAAAA"
        + "AAABAAAAAgAAAD0ABAAGAAAAkQAAAJAAAAAMAAgABgAAAJIAAAABAAAAKwAAAJEAAAAbAAAAIgAAAFAABgCCAAAAkwAAAJIAAACS"
        + "AAAAkgAAAAwACACCAAAAlAAAAAEAAAAuAAAAjAAAAI8AAACTAAAAPQAEAGUAAACWAAAAdAAAAE8ACACCAAAAlwAAAJYAAACWAAAA"
        + "AAAAAAEAAAACAAAAhQAFAIIAAACZAAAAlwAAAJQAAABBAAUAXQAAAKEAAACbAAAAMAAAAD0ABAAGAAAAogAAAKEAAABBAAYApAAA"
        + "AKUAAACfAAAAPAAAADAAAAA9AAQABgAAAKYAAAClAAAAQQAGAKQAAACoAAAAnwAAADwAAAA2AAAAPQAEAAYAAACpAAAAqAAAAPcA"
        + "AwADAQAAAAAAAPsAAwAwAAAA8QAAAPgAAgDxAAAAvAAFABcAAAD0AAAAogAAAKYAAAD3AAMA9gAAAAAAAAD6AAQA9AAAAPUAAAD2"
        + "AAAA+AACAPUAAAD5AAIAAwEAAPgAAgD2AAAAvgAFABcAAAD5AAAAogAAAKkAAAD3AAMA+wAAAAAAAAD6AAQA+QAAAPoAAAD7AAAA"
        + "+AACAPoAAAD5AAIAAwEAAPgAAgD7AAAAgwAFAAYAAAD+AAAAogAAAKYAAACDAAUABgAAAAEBAACpAAAApgAAAIgABQAGAAAAAgEA"
        + "AP4AAAABAQAA+QACAAMBAAD4AAIAAwEAAPUACQAGAAAAHwEAABsAAAD1AAAAIgAAAPoAAAACAQAA+wAAAEEABQBdAAAArQAAAJsA"
        + "AAA2AAAAPQAEAAYAAACuAAAArQAAAEEABgCkAAAAsQAAAJ8AAAA8AAAAsAAAAD0ABAAGAAAAsgAAALEAAABBAAYApAAAALQAAACf"
        + "AAAAPAAAAHUAAAA9AAQABgAAALUAAAC0AAAA9wADABsBAAAAAAAA+wADADAAAAAJAQAA+AACAAkBAAC8AAUAFwAAAAwBAACuAAAA"
        + "sgAAAPcAAwAOAQAAAAAAAPoABAAMAQAADQEAAA4BAAD4AAIADQEAAPkAAgAbAQAA+AACAA4BAAC+AAUAFwAAABEBAACuAAAAtQAA"
        + "APcAAwATAQAAAAAAAPoABAARAQAAEgEAABMBAAD4AAIAEgEAAPkAAgAbAQAA+AACABMBAACDAAUABgAAABYBAACuAAAAsgAAAIMA"
        + "BQAGAAAAGQEAALUAAACyAAAAiAAFAAYAAAAaAQAAFgEAABkBAAD5AAIAGwEAAPgAAgAbAQAA9QAJAAYAAAAgAQAAGwAAAA0BAAAi"
        + "AAAAEgEAABoBAAATAQAADAAHAAYAAAC6AAAAAQAAACgAAAAfAQAAIAEAAEEABQC9AAAAvgAAAJ8AAABKAAAAPQAEAGUAAAC/AAAA"
        + "vgAAAE8ACACCAAAAwAAAAL8AAAC/AAAAAAAAAAEAAAACAAAAQQAGAKQAAADCAAAAnwAAAEoAAAB1AAAAPQAEAAYAAADDAAAAwgAA"
        + "AIUABQAGAAAAxAAAALoAAADDAAAAUAAGAIIAAADFAAAAxAAAAMQAAADEAAAADAAIAIIAAADGAAAAAQAAAC4AAACZAAAAwAAAAMUA"
        + "AABRAAUABgAAAMsAAADGAAAAAAAAAFEABQAGAAAAzAAAAMYAAAABAAAAUQAFAAYAAADNAAAAxgAAAAIAAABQAAcAZQAAAM4AAADL"
        + "AAAAzAAAAM0AAAB3AAAAPgADAMgAAADOAAAA/QABADgAAQA=";

    private static final class LodHeap {
        final int index;
        final long capacityBytes;
        final TlsfAllocator allocator;
        final GpuBuffer buffer;
        int liveAllocs;
        int pendingFrees;
        boolean retired;

        LodHeap(int index, long capacityBytes, GpuBuffer buffer) {
            this.index = index;
            this.capacityBytes = capacityBytes;
            this.allocator = new TlsfAllocator(new TlsfAllocator.Heap(capacityBytes));
            this.buffer = buffer;
        }
    }

    private record PendingFree(LodHeap heap, TlsfAllocator.Allocation alloc, int vertBytes) {}

    // Configuration and VRAM telemetry.
    private final long defaultHeapBytes;
    private final String maxVramOverrideProp;
    private final int uploadBudgetPerFrame;
    private final long[] memQueryScratch = new long[3];
    private final byte[] memInfoBuf = new byte[LodBridgeCodec.MGM1_MEM_INFO_BYTES];
    private final byte[] lastPublishedMemInfo = new byte[LodBridgeCodec.MGM1_MEM_INFO_BYTES];
    private boolean hasPublishedMemInfo;
    private long lastMemQueryNs;
    private boolean hasMemQuery;
    private long deviceBudgetBytes;
    private long deviceUsedBytes;
    private int deviceMemFlags;
    private long lodBudgetBytes;
    private long lodUsedBytes;
    private long deferredFreeBytes;
    private long totalHeapBytes;
    private long deferredBufferBytes;
    private int worldEpoch = 1;
    private int lastRegionsDrawn;
    private long lastTrisDrawn;
    private boolean warnedAllocFail;
    private boolean warnedBadRecord;
    private boolean warnedCompileFail;
    private boolean warnedRenderFail;
    private boolean compileFailed;

    // Persistent heaps and 3-frame deferred-free rings.
    private GpuDevice activeDevice;
    private int frameSlot;
    private final ArrayList<LodHeap> heaps = new ArrayList<>();
    private final List<ArrayList<PendingFree>> deferredFrees = new ArrayList<>(FRAMES_IN_FLIGHT);
    private final List<ArrayList<GpuBuffer>> deferredBuffers = new ArrayList<>(FRAMES_IN_FLIGHT);

    // Shared static sequential u32 quad IBO and 3-frame ringed dynamic buffers.
    private GpuBuffer quadIbo;
    private int quadIboQuads;
    private final GpuBuffer[] instanceBufs = new GpuBuffer[FRAMES_IN_FLIGHT];
    private final GpuBuffer[] indirectBufs = new GpuBuffer[FRAMES_IN_FLIGHT];
    private final GpuBuffer[] frameUbos = new GpuBuffer[FRAMES_IN_FLIGHT];

    // Lazily compiled pipelines keyed by variant (0..5) for the active RenderPassLayout.Subpass.
    private RenderPassLayout.Subpass pipelineSubpass;
    private final CompiledRenderPipeline[] pipelines = new CompiledRenderPipeline[VARIANT_COUNT];

    // Reusable CPU staging buffers (allocated lazily on first use).
    private byte[] pollScratch = EMPTY_BYTES;
    private byte[] stalledCmd;
    private int stalledCmdLen;
    private ByteBuffer uploadDirect;
    private ByteBuffer instanceScratch;
    private ByteBuffer indirectScratch;
    private ByteBuffer frameUboScratch;

    // Flat SoA region table (dense, O(1) swap-remove, capped at 65,536).
    private final Long2IntOpenHashMap[] slotMaps = new Long2IntOpenHashMap[LodBridgeCodec.MAX_MOD_SLOTS];
    private int regionCount;
    private int regionCap;
    private int[] rModSlot = new int[0];
    private long[] rId = new long[0];
    private int[] rDim = new int[0];
    private byte[] rPass = new byte[0];
    private byte[] rFormat = new byte[0];
    private byte[] rLodLevel = new byte[0];
    private byte[] rFlags = new byte[0];
    private double[] rOriginX = new double[0];
    private double[] rOriginY = new double[0];
    private double[] rOriginZ = new double[0];
    private float[] rScaleXz = new float[0];
    private float[] rScaleY = new float[0];
    private float[] rMinX = new float[0];
    private float[] rMinY = new float[0];
    private float[] rMinZ = new float[0];
    private float[] rMaxX = new float[0];
    private float[] rMaxY = new float[0];
    private float[] rMaxZ = new float[0];
    private float[] rMinDist = new float[0];
    private float[] rMaxDist = new float[0];
    private float[] rFade = new float[0];
    private int[] rHeapIdx = new int[0];
    private int[] rFirstVertex = new int[0];
    private int[] rVertCount = new int[0];
    private int[] rVertBytes = new int[0];
    private TlsfAllocator.Allocation[] rAlloc = new TlsfAllocator.Allocation[0];

    // Per-frame culling & counting-sort scratch (zero-alloc after warmup).
    private final Matrix4f capturedProj = new Matrix4f();
    private boolean hasCapturedProj;
    private final Matrix4f viewProjScratch = new Matrix4f();
    private final float[] mat16Scratch = new float[16];
    private final float[] frustumPlanes = new float[24];
    private int[] visRegion = new int[0];
    private int[] visBucket = new int[0];
    private float[] visRelX = new float[0];
    private float[] visRelY = new float[0];
    private float[] visRelZ = new float[0];
    private int[] sortedOrder = new int[0];
    private int[] bucketCounts = new int[0];
    private int[] bucketStarts = new int[0];
    private int[] bucketCursor = new int[0];
    private long[] bucketIndirectOff = new long[0];

    // Prepared frame state consumed by renderPass().
    private boolean framePrepared;
    private int preparedFrameSlot;
    private int preparedHeapCount;
    private int preparedVisCount;
    private int preparedOpaqueCount;
    private int preparedTranslucentCount;
    private boolean preparedUseMdi;
    private boolean preparedNonZeroFirstInstance;
    private int preparedMaxIndirectDraws;
    private boolean preparedHasQuads;

    /** Creates a renderer configured from {@code marrow.lod.*} JVM system properties. */
    public Mc264LodRenderer() {
        this(
            DEFAULT_HEAP_BYTES,
            System.getProperty(LodBridgeCodec.PROP_MAX_VRAM_MB),
            LodBridgeCodec.parseUploadBudgetBytes(System.getProperty(LodBridgeCodec.PROP_UPLOAD_BUDGET_MB))
        );
    }

    /** Package-private constructor for deterministic unit tests. */
    Mc264LodRenderer(long heapBytes, String maxVramOverrideProp, int uploadBudgetPerFrame) {
        this.defaultHeapBytes = Math.max(1024L, heapBytes);
        this.maxVramOverrideProp = maxVramOverrideProp;
        this.uploadBudgetPerFrame = Math.max(64, uploadBudgetPerFrame);
        this.lodBudgetBytes = LodBridgeCodec.computeLodBudgetBytes(0L, maxVramOverrideProp);
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            deferredFrees.add(new ArrayList<>());
            deferredBuffers.add(new ArrayList<>());
        }
    }

    /** Returns a copy of the precompiled {@code lod_v16.vert} Vulkan 1.0 SPIR-V bytes. */
    public static byte[] lodV16VertSpv() {
        return Base64.getDecoder().decode(LOD_V16_VERT_B64);
    }

    /** Returns a copy of the precompiled {@code lod_v16.frag} (no discard) Vulkan 1.0 SPIR-V bytes. */
    public static byte[] lodV16FragSpv() {
        return Base64.getDecoder().decode(LOD_V16_FRAG_B64);
    }

    /** Returns a copy of the precompiled {@code lod_v16.frag -DLOD_DITHER} Vulkan 1.0 SPIR-V bytes. */
    public static byte[] lodV16DitherFragSpv() {
        return Base64.getDecoder().decode(LOD_V16_DITHER_FRAG_B64);
    }

    /** Captures the live view-bobbed projection matrix from {@code GameRenderer.renderLevel}. */
    public void captureProjectionMatrix(Matrix4fc proj) {
        if (proj != null) {
            capturedProj.set(proj);
            hasCapturedProj = true;
        }
    }

    /** Returns {@code true} when any region, stalled upload, or deferred free is still live. */
    public boolean hasLiveOrPending() {
        return regionCount > 0 || stalledCmd != null || deferredFreeBytes > 0L || deferredBufferBytes > 0L;
    }

    /**
     * Lazily ensures {@code marrow.lod_cmd_ring} and {@code marrow.gpu_meta_ring} are allocated
     * and published before client hooks run, and refreshes throttled GPU memory telemetry.
     */
    public void syncBeforeHooks(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized() || runtime.isDedicatedServer()) {
            return;
        }
        if (runtime.isRenderCapActive()) {
            runtime.lodCmdRing();
            runtime.gpuMetaRing();
            refreshDeviceMemory(false);
            publishMemInfoIfChanged(runtime, false);
        }
    }

    /**
     * Drains {@code MLD1} commands (bounded by {@code uploadBudgetPerFrame}), advances the 3-frame
     * deferred-free ring, culls visible regions in {@code activeDim}, and uploads instance/indirect/UBO
     * buffers. Must be called on the render thread <b>outside</b> any open {@link RenderPass}.
     */
    public void prepareFrame(
        Minecraft mc, HostCoreRuntime runtime, LevelRenderState lrs, int activeDim
    ) {
        framePrepared = false;
        preparedVisCount = 0;
        preparedOpaqueCount = 0;
        preparedTranslucentCount = 0;
        preparedHasQuads = false;
        if (mc == null || runtime == null || runtime.isShutdown() || runtime.isDedicatedServer()) {
            hasCapturedProj = false;
            return;
        }
        boolean renderCap = runtime.isRenderCapActive();
        if (!renderCap && !hasLiveOrPending() && runtime.lodCmdRingUsedBytes() == 0L) {
            hasCapturedProj = false;
            return;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            hasCapturedProj = false;
            return;
        }
        if (activeDevice != null && activeDevice != device) {
            closeGpuResources();
            clearAllRegionsImmediate();
            bumpWorldEpoch();
            compileFailed = false;
            warnedCompileFail = false;
            warnedRenderFail = false;
        }
        activeDevice = device;

        advanceFrameSlot();
        refreshDeviceMemory(false);

        CommandEncoder encoder = device.createCommandEncoder();
        drainCommands(runtime, device, encoder);
        reclaimEmptyHeaps(regionCount == 0);

        // Publish latest telemetry (including the previous frame's drawn counts) before resetting.
        if (renderCap) {
            runtime.lodCmdRing();
            runtime.gpuMetaRing();
            publishMemInfoIfChanged(runtime, false);
        }
        lastRegionsDrawn = 0;
        lastTrisDrawn = 0L;

        if (regionCount == 0 || compileFailed || lrs == null || lrs.cameraRenderState == null) {
            hasCapturedProj = false;
            return;
        }
        CameraRenderState cam = lrs.cameraRenderState;
        Vec3 camPos = cam.pos;
        if (camPos == null || cam.viewRotationMatrix == null || cam.projectionMatrix == null) {
            hasCapturedProj = false;
            return;
        }
        Matrix4fc proj = hasCapturedProj ? capturedProj : cam.projectionMatrix;
        hasCapturedProj = false;
        viewProjScratch.set(proj).mul(cam.viewRotationMatrix);

        DeviceInfo devInfo = device.getDeviceInfo();
        boolean zZeroToOne = devInfo == null || devInfo.isZZeroToOne();
        int maxQuads = cullAndBucket(activeDim, camPos.x, camPos.y, camPos.z, viewProjScratch, zZeroToOne);
        if (preparedVisCount == 0) {
            return;
        }

        try {
            if (maxQuads > 0) {
                ensureQuadIbo(device, encoder, maxQuads);
                preparedHasQuads = true;
            }
            DeviceFeatures feats = devInfo != null ? devInfo.features() : null;
            DeviceLimits limits = devInfo != null ? devInfo.limits() : null;
            HintsAndWorkarounds hints = devInfo != null ? devInfo.hintsAndWorkarounds() : null;
            boolean nonZeroFirst = feats != null && feats.nonZeroFirstInstance();
            int maxInd = limits != null ? limits.maxDrawIndirectDrawCount() : 0;
            boolean mdiIssues = hints != null && hints.multiDrawIndirectHasKnownIssues();
            boolean useMdi = feats != null
                && feats.drawIndirect()
                && feats.multiDrawIndirect()
                && nonZeroFirst
                && !mdiIssues
                && maxInd >= 1;

            uploadFrameBuffers(device, encoder, cam.fogData, useMdi);
            preparedFrameSlot = frameSlot;
            preparedUseMdi = useMdi;
            preparedNonZeroFirstInstance = nonZeroFirst;
            preparedMaxIndirectDraws = Math.max(1, maxInd);
            framePrepared = true;
        } catch (RuntimeException ex) {
            if (!warnedRenderFail) {
                warnedRenderFail = true;
                System.err.println("[Marrow] WARN: LOD_PREPARE_FAIL: " + ex);
            }
        }
    }

    /**
     * Records prepared LOD draws for {@code passKind} ({@link LodBridgeCodec#PASS_OPAQUE} or
     * {@link LodBridgeCodec#PASS_TRANSLUCENT}) into the already-open main {@link RenderPass}.
     */
    public void renderPass(Minecraft mc, RenderPass rp, int passKind) {
        if (!framePrepared || compileFailed || rp == null || mc == null || mc.gameRenderer == null) {
            return;
        }
        int passCount = passKind == LodBridgeCodec.PASS_OPAQUE ? preparedOpaqueCount : preparedTranslucentCount;
        if (passCount <= 0) {
            return;
        }
        GpuDevice device = activeDevice;
        GpuTextureView lightmap = mc.gameRenderer.levelLightmap();
        if (device == null || lightmap == null || lightmap.isClosed()) {
            return;
        }
        GpuBuffer instBuf = instanceBufs[preparedFrameSlot];
        GpuBuffer uboBuf = frameUbos[preparedFrameSlot];
        if (instBuf == null || instBuf.isClosed() || uboBuf == null || uboBuf.isClosed()) {
            return;
        }
        GpuBuffer indBuf = preparedUseMdi ? indirectBufs[preparedFrameSlot] : null;
        if (preparedUseMdi && (indBuf == null || indBuf.isClosed())) {
            return;
        }
        RenderPassLayout.Subpass subpass = rp.activeSubpass();
        if (subpass == null) {
            return;
        }
        if (pipelineSubpass != null && !pipelineSubpass.equals(subpass)) {
            closePipelines();
        }
        pipelineSubpass = subpass;

        int vStart = passKind == LodBridgeCodec.PASS_OPAQUE ? VAR_OPAQUE_CULL : VAR_TRANS_CULL;
        int vEnd = passKind == LodBridgeCodec.PASS_OPAQUE ? VAR_OPAQUE_DITHER_DOUBLE : VAR_TRANS_DOUBLE;
        GpuSampler lmSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

        rp.pushDebugGroup(passKind == LodBridgeCodec.PASS_OPAQUE ? DBG_OPAQUE : DBG_TRANSLUCENT);
        try {
            rp.setUniform(UNIFORM_FRAME, uboBuf.slice(0L, FRAME_UBO_BYTES));
            rp.setUniform(UNIFORM_LIGHTMAP, lightmap, lmSampler);
            boolean boundFullInst = false;
            if (preparedUseMdi || preparedNonZeroFirstInstance) {
                rp.setVertexBuffer(1, instBuf.slice(0L, (long) preparedVisCount * INSTANCE_STRIDE));
                boundFullInst = true;
            }
            boolean boundQuadIbo = false;
            int lastBoundHeap = -1;
            int heapCnt = preparedHeapCount;
            for (int variant = vStart; variant <= vEnd; variant++) {
                CompiledRenderPipeline pipe = null;
                boolean pipeBound = false;
                for (int fmt = 0; fmt < FORMAT_COUNT; fmt++) {
                    boolean isQuad = fmt == LodBridgeCodec.FMT_QUAD_V16;
                    if (isQuad && (!preparedHasQuads || quadIbo == null || quadIbo.isClosed())) {
                        continue;
                    }
                    int baseBucket = (variant * FORMAT_COUNT + fmt) * heapCnt;
                    for (int h = 0; h < heapCnt; h++) {
                        int b = baseBucket + h;
                        int cnt = bucketCounts[b];
                        if (cnt <= 0) {
                            continue;
                        }
                        LodHeap heap = heaps.get(h);
                        if (heap == null || heap.buffer == null || heap.buffer.isClosed()) {
                            continue;
                        }
                        if (!pipeBound) {
                            pipe = getOrCompilePipeline(device, subpass, variant);
                            if (pipe == null) {
                                return;
                            }
                            rp.setPipeline(pipe);
                            pipeBound = true;
                        }
                        if (lastBoundHeap != h) {
                            rp.setVertexBuffer(0, heap.buffer.slice());
                            lastBoundHeap = h;
                        }
                        if (isQuad && !boundQuadIbo) {
                            rp.setIndexBuffer(quadIbo, IndexType.INT);
                            boundQuadIbo = true;
                        }
                        int start = bucketStarts[b];
                        if (preparedUseMdi) {
                            int stride = isQuad ? RenderPass.INDIRECT_INDEXED_DRAW_SIZE : RenderPass.INDIRECT_DRAW_SIZE;
                            long off = bucketIndirectOff[b];
                            int rem = cnt;
                            while (rem > 0) {
                                int chunk = Math.min(rem, preparedMaxIndirectDraws);
                                long bytes = (long) chunk * stride;
                                if (isQuad) {
                                    rp.drawIndexedIndirect(indBuf.slice(off, bytes), chunk);
                                } else {
                                    rp.drawIndirect(indBuf.slice(off, bytes), chunk);
                                }
                                off += bytes;
                                rem -= chunk;
                            }
                        } else {
                            for (int k = start; k < start + cnt; k++) {
                                int ri = visRegion[sortedOrder[k]];
                                int vc = rVertCount[ri];
                                int fv = rFirstVertex[ri];
                                int firstInst;
                                if (boundFullInst) {
                                    firstInst = k;
                                } else {
                                    rp.setVertexBuffer(1, instBuf.slice((long) k * INSTANCE_STRIDE, INSTANCE_STRIDE));
                                    firstInst = 0;
                                }
                                if (isQuad) {
                                    rp.drawIndexed((vc >>> 2) * 6, 1, 0, fv, firstInst);
                                } else {
                                    rp.draw(vc, 1, fv, firstInst);
                                }
                            }
                        }
                        lastRegionsDrawn += cnt;
                        for (int k = start; k < start + cnt; k++) {
                            int vc = rVertCount[visRegion[sortedOrder[k]]];
                            lastTrisDrawn += isQuad ? (long) (vc >>> 2) * 2L : (long) (vc / 3);
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            if (!warnedRenderFail) {
                warnedRenderFail = true;
                System.err.println("[Marrow] WARN: LOD_RENDER_FAIL: " + ex);
            }
        } finally {
            rp.setVertexBuffer(1, null);
            rp.popDebugGroup();
        }
    }

    /** Frees all live LOD regions and resets the command ring on world change or disconnect. */
    public void onWorldChanged(HostCoreRuntime runtime) {
        bumpWorldEpoch();
        stalledCmd = null;
        stalledCmdLen = 0;
        if (runtime != null) {
            runtime.clearLodCmdRing();
        }
        clearAllRegionsDeferred();
        reclaimEmptyHeaps(true);
        framePrepared = false;
        preparedVisCount = 0;
        preparedOpaqueCount = 0;
        preparedTranslucentCount = 0;
        hasCapturedProj = false;
        lastRegionsDrawn = 0;
        lastTrisDrawn = 0L;
        if (runtime != null && !runtime.isShutdown() && !runtime.isDedicatedServer()
            && (runtime.isRenderCapActive() || runtime.gpuMetaRingAddress() != 0L)) {
            publishMemInfoIfChanged(runtime, true);
        }
    }

    @Override
    public void close() {
        stalledCmd = null;
        stalledCmdLen = 0;
        framePrepared = false;
        preparedVisCount = 0;
        preparedOpaqueCount = 0;
        preparedTranslucentCount = 0;
        hasCapturedProj = false;
        clearAllRegionsImmediate();
        closeGpuResources();
        activeDevice = null;
    }

    private void bumpWorldEpoch() {
        worldEpoch++;
        if (worldEpoch == 0) {
            worldEpoch = 1;
        }
    }

    // -------------------------------------------------------------------------
    // Deferred-free ring & heap management
    // -------------------------------------------------------------------------

    void advanceFrameSlot() {
        frameSlot = (frameSlot + 1) % FRAMES_IN_FLIGHT;
        ArrayList<PendingFree> frees = deferredFrees.get(frameSlot);
        if (!frees.isEmpty()) {
            for (int i = 0; i < frees.size(); i++) {
                PendingFree pf = frees.get(i);
                if (!pf.alloc.isFreed()) {
                    pf.heap.allocator.free(pf.alloc);
                }
                if (pf.heap.pendingFrees > 0) {
                    pf.heap.pendingFrees--;
                }
                deferredFreeBytes = Math.max(0L, deferredFreeBytes - pf.vertBytes);
            }
            frees.clear();
        }
        ArrayList<GpuBuffer> bufs = deferredBuffers.get(frameSlot);
        if (!bufs.isEmpty()) {
            for (int i = 0; i < bufs.size(); i++) {
                GpuBuffer b = bufs.get(i);
                if (b != null) {
                    deferredBufferBytes = Math.max(0L, deferredBufferBytes - b.size());
                    if (!b.isClosed()) {
                        b.close();
                    }
                }
            }
            bufs.clear();
        }
    }

    private void retireBuffer(GpuBuffer buf) {
        if (buf == null || buf.isClosed()) {
            return;
        }
        deferredBuffers.get(frameSlot).add(buf);
        deferredBufferBytes += buf.size();
    }

    private void reclaimEmptyHeaps(boolean reclaimLast) {
        int liveHeaps = 0;
        for (int i = 0; i < heaps.size(); i++) {
            LodHeap h = heaps.get(i);
            if (h != null && !h.retired) {
                liveHeaps++;
            }
        }
        for (int i = heaps.size() - 1; i >= 0; i--) {
            LodHeap h = heaps.get(i);
            if (h == null || h.retired) {
                continue;
            }
            if (!reclaimLast && liveHeaps <= 1) {
                break;
            }
            if (h.liveAllocs == 0 && h.pendingFrees == 0 && h.allocator.isCompletelyFree()) {
                h.retired = true;
                totalHeapBytes = Math.max(0L, totalHeapBytes - h.capacityBytes);
                if (h.buffer != null) {
                    retireBuffer(h.buffer);
                }
                heaps.set(i, null);
                liveHeaps--;
            }
        }
        while (!heaps.isEmpty() && heaps.get(heaps.size() - 1) == null) {
            heaps.remove(heaps.size() - 1);
        }
    }

    private long chosenHeapBytes(int minNeeded) {
        long cap = defaultHeapBytes;
        if (lodBudgetBytes > 0L && lodBudgetBytes < cap) {
            cap = Math.max(Math.min(MIN_HEAP_BYTES, defaultHeapBytes), lodBudgetBytes);
        }
        if (cap < minNeeded) {
            cap = minNeeded;
        }
        // Align up to 32 bytes to match TlsfAllocator's internal block alignment.
        return (cap + 31L) & ~31L;
    }

    private long hardHeapCapBytes(long heapBytes) {
        // Allow one extra heap of slack for TLSF fragmentation and in-flight 3-frame replacements.
        long base = lodBudgetBytes > 0L ? lodBudgetBytes : LodBridgeCodec.DEFAULT_FALLBACK_BUDGET_BYTES;
        long cap = (Long.MAX_VALUE - base < heapBytes) ? Long.MAX_VALUE : (base + heapBytes);
        return Math.max(cap, heapBytes);
    }

    private static final class AllocResult {
        LodHeap heap;
        TlsfAllocator.Allocation alloc;
    }

    private final AllocResult allocScratch = new AllocResult();

    private boolean allocateVertexRange(GpuDevice device, int vertBytes) {
        allocScratch.heap = null;
        allocScratch.alloc = null;
        for (int i = 0; i < heaps.size(); i++) {
            LodHeap h = heaps.get(i);
            if (h == null || h.retired) {
                continue;
            }
            TlsfAllocator.Allocation a = h.allocator.allocate(vertBytes, ALLOC_ALIGN_BYTES);
            if (a != null) {
                allocScratch.heap = h;
                allocScratch.alloc = a;
                return true;
            }
        }
        long heapBytes = chosenHeapBytes(vertBytes);
        if (totalHeapBytes > hardHeapCapBytes(heapBytes) - heapBytes) {
            return false;
        }
        int slotIdx = -1;
        for (int i = 0; i < heaps.size(); i++) {
            if (heaps.get(i) == null) {
                slotIdx = i;
                break;
            }
        }
        if (slotIdx < 0) {
            slotIdx = heaps.size();
        }
        final int labelIdx = slotIdx;
        GpuBuffer buf = null;
        if (device != null) {
            buf = device.createBuffer(
                () -> "marrow_lod_heap_" + labelIdx,
                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                heapBytes
            );
        }
        LodHeap created = new LodHeap(slotIdx, heapBytes, buf);
        TlsfAllocator.Allocation a = created.allocator.allocate(vertBytes, ALLOC_ALIGN_BYTES);
        if (a == null) {
            if (buf != null) {
                buf.close();
            }
            return false;
        }
        if (slotIdx == heaps.size()) {
            heaps.add(created);
        } else {
            heaps.set(slotIdx, created);
        }
        totalHeapBytes += heapBytes;
        allocScratch.heap = created;
        allocScratch.alloc = a;
        return true;
    }

    // -------------------------------------------------------------------------
    // MLD1 FIFO command drain & region table
    // -------------------------------------------------------------------------

    private void drainCommands(HostCoreRuntime runtime, GpuDevice device, CommandEncoder encoder) {
        long uploaded = 0L;
        int upserts = 0;
        int cmds = 0;

        if (stalledCmd != null) {
            int res = applyCommand(stalledCmd, stalledCmdLen, device, encoder);
            if (res == APPLY_STALL) {
                return;
            }
            if (res > 0) {
                uploaded += res;
                upserts++;
            }
            stalledCmd = null;
            stalledCmdLen = 0;
            cmds++;
        }

        while (cmds < MAX_COMMANDS_PER_FRAME) {
            int nextLen = runtime.peekLodCommandLength();
            if (nextLen < 0) {
                break;
            }
            if (nextLen > LodBridgeCodec.MAX_MLD1_RECORD_BYTES) {
                runtime.pollLodCommand(EMPTY_BYTES);
                warnBadRecord("oversized MLD1 record len=" + nextLen);
                cmds++;
                continue;
            }
            if (nextLen >= LodBridgeCodec.UPSERT_HEADER_BYTES) {
                long estVerts = nextLen - LodBridgeCodec.UPSERT_HEADER_BYTES;
                if (upserts > 0 && uploaded + estVerts > uploadBudgetPerFrame) {
                    break;
                }
            }
            ensurePollScratch(nextLen);
            int got = runtime.pollLodCommand(pollScratch);
            if (got < 0) {
                break;
            }
            if (got > pollScratch.length) {
                warnBadRecord("truncated MLD1 record got=" + got);
                cmds++;
                continue;
            }
            int res = applyCommand(pollScratch, got, device, encoder);
            if (res == APPLY_STALL) {
                stalledCmd = Arrays.copyOf(pollScratch, got);
                stalledCmdLen = got;
                break;
            }
            if (res > 0) {
                uploaded += res;
                upserts++;
            }
            cmds++;
        }
    }

    /** Package-private drain directly from a {@link DualSpscRing} for headless unit tests. */
    int drainRingForTest(DualSpscRing ring) {
        long uploaded = 0L;
        int upserts = 0;
        int cmds = 0;
        if (stalledCmd != null) {
            int res = applyCommand(stalledCmd, stalledCmdLen, null, null);
            if (res == APPLY_STALL) {
                return 0;
            }
            if (res > 0) {
                uploaded += res;
                upserts++;
            }
            stalledCmd = null;
            stalledCmdLen = 0;
            cmds++;
        }
        while (cmds < MAX_COMMANDS_PER_FRAME) {
            int nextLen = ring.peekLength();
            if (nextLen < 0) {
                break;
            }
            if (nextLen >= LodBridgeCodec.UPSERT_HEADER_BYTES) {
                long estVerts = nextLen - LodBridgeCodec.UPSERT_HEADER_BYTES;
                if (upserts > 0 && uploaded + estVerts > uploadBudgetPerFrame) {
                    break;
                }
            }
            ensurePollScratch(nextLen);
            int got = ring.tryPop(pollScratch, 0, nextLen);
            if (got < 0) {
                break;
            }
            int res = applyCommand(pollScratch, got, null, null);
            if (res == APPLY_STALL) {
                stalledCmd = Arrays.copyOf(pollScratch, got);
                stalledCmdLen = got;
                break;
            }
            if (res > 0) {
                uploaded += res;
                upserts++;
            }
            cmds++;
        }
        return cmds;
    }

    private static final int APPLY_OK = 0;
    private static final int APPLY_STALL = -1;

    /** Returns uploaded vertex bytes ({@code > 0}), {@link #APPLY_OK}, or {@link #APPLY_STALL}. */
    int applyCommand(byte[] buf, int len, GpuDevice device, CommandEncoder encoder) {
        if (!LodBridgeCodec.hasValidMld1Header(buf, 0, len)) {
            warnBadRecord("invalid MLD1 header len=" + len);
            return APPLY_OK;
        }
        int op = LodBridgeCodec.getIntLE(buf, 4);
        int modSlot = LodBridgeCodec.getIntLE(buf, 8);
        int arg0 = LodBridgeCodec.getIntLE(buf, 12);
        switch (op) {
            case LodBridgeCodec.OP_UPSERT -> {
                if (modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS
                    || len < LodBridgeCodec.UPSERT_HEADER_BYTES
                    || arg0 != len - LodBridgeCodec.UPSERT_HEADER_BYTES) {
                    warnBadRecord("malformed MLD1 UPSERT len=" + len + " arg0=" + arg0 + " slot=" + modSlot);
                    return APPLY_OK;
                }
                RegionDesc desc = LodBridgeCodec.decodeDesc(buf, LodBridgeCodec.MLD1_HEADER_BYTES);
                if (!LodBridgeCodec.isValidUpsert(desc, arg0)) {
                    warnBadRecord("invalid MLD1 UPSERT descriptor slot=" + modSlot);
                    return APPLY_OK;
                }
                return applyUpsert(modSlot, desc, buf, LodBridgeCodec.UPSERT_HEADER_BYTES, arg0, device, encoder);
            }
            case LodBridgeCodec.OP_REMOVE -> {
                if (len != LodBridgeCodec.REMOVE_BYTES || modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS) {
                    warnBadRecord("malformed MLD1 REMOVE len=" + len);
                    return APPLY_OK;
                }
                removeRegion(modSlot, LodBridgeCodec.getLongLE(buf, 16));
                return APPLY_OK;
            }
            case LodBridgeCodec.OP_SET_VISIBLE -> {
                if (len != LodBridgeCodec.SET_VISIBLE_BYTES || modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS
                    || (arg0 != 0 && arg0 != 1)) {
                    warnBadRecord("malformed MLD1 SET_VISIBLE len=" + len);
                    return APPLY_OK;
                }
                long id = LodBridgeCodec.getLongLE(buf, 16);
                float fade = Float.intBitsToFloat(LodBridgeCodec.getIntLE(buf, 24));
                setVisible(modSlot, id, arg0 == 1, fade);
                return APPLY_OK;
            }
            case LodBridgeCodec.OP_CLEAR_MOD -> {
                if (len != LodBridgeCodec.CLEAR_BYTES || modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS) {
                    warnBadRecord("malformed MLD1 CLEAR_MOD len=" + len);
                    return APPLY_OK;
                }
                clearMod(modSlot);
                return APPLY_OK;
            }
            case LodBridgeCodec.OP_CLEAR_ALL -> {
                if (len != LodBridgeCodec.CLEAR_BYTES) {
                    warnBadRecord("malformed MLD1 CLEAR_ALL len=" + len);
                    return APPLY_OK;
                }
                clearAllRegionsDeferred();
                return APPLY_OK;
            }
            default -> {
                warnBadRecord("unknown MLD1 op=" + op);
                return APPLY_OK;
            }
        }
    }

    private int applyUpsert(
        int modSlot, RegionDesc desc, byte[] src, int vOff, int vertBytes,
        GpuDevice device, CommandEncoder encoder
    ) {
        Long2IntOpenHashMap map = slotMaps[modSlot];
        int existingIdx = map != null ? map.get(desc.id()) : -1;
        int oldBytes = existingIdx >= 0 ? rVertBytes[existingIdx] : 0;
        if (existingIdx < 0 && regionCount >= LodBridgeCodec.MAX_REGIONS) {
            warnAllocFail("region cap " + LodBridgeCodec.MAX_REGIONS + " reached");
            return APPLY_OK;
        }
        long baseUsed = Math.max(0L, lodUsedBytes - oldBytes);
        if (vertBytes > lodBudgetBytes || baseUsed > lodBudgetBytes - vertBytes) {
            warnAllocFail("LOD budget exceeded: need=" + (baseUsed + vertBytes) + " budget=" + lodBudgetBytes);
            return APPLY_OK;
        }
        if (!allocateVertexRange(device, vertBytes)) {
            if (deferredFreeBytes > 0L) {
                return APPLY_STALL;
            }
            warnAllocFail("TLSF heap allocation failed for " + vertBytes + " B");
            return APPLY_OK;
        }
        LodHeap heap = allocScratch.heap;
        TlsfAllocator.Allocation alloc = allocScratch.alloc;
        long byteOff = alloc.getOffsetFromHeap();
        if (encoder != null && heap.buffer != null) {
            ByteBuffer direct = ensureUploadDirect(vertBytes);
            direct.clear();
            direct.put(src, vOff, vertBytes);
            direct.flip();
            encoder.writeToBuffer(heap.buffer.slice(byteOff, vertBytes), direct);
        }
        heap.liveAllocs++;

        int idx;
        if (existingIdx >= 0) {
            deferFreeRegionAlloc(existingIdx);
            idx = existingIdx;
        } else {
            ensureRegionCapacity(regionCount + 1);
            idx = regionCount++;
            if (map == null) {
                map = new Long2IntOpenHashMap();
                map.defaultReturnValue(-1);
                slotMaps[modSlot] = map;
            }
            map.put(desc.id(), idx);
        }

        rModSlot[idx] = modSlot;
        rId[idx] = desc.id();
        rDim[idx] = desc.dim();
        rPass[idx] = (byte) desc.pass();
        rFormat[idx] = (byte) desc.format();
        rLodLevel[idx] = (byte) desc.lodLevel();
        rFlags[idx] = (byte) desc.flags();
        rOriginX[idx] = desc.originX();
        rOriginY[idx] = desc.originY();
        rOriginZ[idx] = desc.originZ();
        rScaleXz[idx] = desc.scaleXz();
        rScaleY[idx] = desc.scaleY();
        rMinX[idx] = desc.minX();
        rMinY[idx] = desc.minY();
        rMinZ[idx] = desc.minZ();
        rMaxX[idx] = desc.maxX();
        rMaxY[idx] = desc.maxY();
        rMaxZ[idx] = desc.maxZ();
        rMinDist[idx] = desc.minDist();
        rMaxDist[idx] = desc.maxDist();
        rFade[idx] = 1.0f;
        rHeapIdx[idx] = heap.index;
        rFirstVertex[idx] = (int) (byteOff >>> 4);
        rVertCount[idx] = vertBytes >>> 4;
        rVertBytes[idx] = vertBytes;
        rAlloc[idx] = alloc;
        lodUsedBytes = baseUsed + vertBytes;
        return vertBytes;
    }

    boolean removeRegion(int modSlot, long id) {
        if (modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS) {
            return false;
        }
        Long2IntOpenHashMap map = slotMaps[modSlot];
        if (map == null) {
            return false;
        }
        int idx = map.get(id);
        if (idx < 0) {
            return false;
        }
        removeAt(idx);
        return true;
    }

    boolean setVisible(int modSlot, long id, boolean visible, float fade) {
        if (modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS || !Float.isFinite(fade)) {
            return false;
        }
        Long2IntOpenHashMap map = slotMaps[modSlot];
        if (map == null) {
            return false;
        }
        int idx = map.get(id);
        if (idx < 0) {
            return false;
        }
        int fl = rFlags[idx] & 0xFF;
        if (visible) {
            fl &= ~LodBridgeCodec.FLAG_HIDDEN;
        } else {
            fl |= LodBridgeCodec.FLAG_HIDDEN;
        }
        rFlags[idx] = (byte) fl;
        rFade[idx] = Math.max(0.0f, Math.min(1.0f, fade));
        return true;
    }

    int clearMod(int modSlot) {
        if (modSlot < 0 || modSlot >= LodBridgeCodec.MAX_MOD_SLOTS) {
            return 0;
        }
        Long2IntOpenHashMap map = slotMaps[modSlot];
        if (map == null || map.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (int i = regionCount - 1; i >= 0; i--) {
            if (rModSlot[i] == modSlot) {
                removeAt(i);
                removed++;
            }
        }
        return removed;
    }

    private void deferFreeRegionAlloc(int idx) {
        TlsfAllocator.Allocation a = rAlloc[idx];
        int hi = rHeapIdx[idx];
        int vb = rVertBytes[idx];
        rAlloc[idx] = null;
        if (a != null && hi >= 0 && hi < heaps.size()) {
            LodHeap h = heaps.get(hi);
            if (h != null) {
                if (h.liveAllocs > 0) {
                    h.liveAllocs--;
                }
                h.pendingFrees++;
                deferredFrees.get(frameSlot).add(new PendingFree(h, a, vb));
                deferredFreeBytes += vb;
            }
        }
    }

    private void removeAt(int idx) {
        int slot = rModSlot[idx];
        long id = rId[idx];
        int vb = rVertBytes[idx];
        Long2IntOpenHashMap map = slotMaps[slot];
        if (map != null) {
            map.remove(id);
        }
        deferFreeRegionAlloc(idx);
        lodUsedBytes = Math.max(0L, lodUsedBytes - vb);
        int last = --regionCount;
        if (idx != last) {
            rModSlot[idx] = rModSlot[last];
            rId[idx] = rId[last];
            rDim[idx] = rDim[last];
            rPass[idx] = rPass[last];
            rFormat[idx] = rFormat[last];
            rLodLevel[idx] = rLodLevel[last];
            rFlags[idx] = rFlags[last];
            rOriginX[idx] = rOriginX[last];
            rOriginY[idx] = rOriginY[last];
            rOriginZ[idx] = rOriginZ[last];
            rScaleXz[idx] = rScaleXz[last];
            rScaleY[idx] = rScaleY[last];
            rMinX[idx] = rMinX[last];
            rMinY[idx] = rMinY[last];
            rMinZ[idx] = rMinZ[last];
            rMaxX[idx] = rMaxX[last];
            rMaxY[idx] = rMaxY[last];
            rMaxZ[idx] = rMaxZ[last];
            rMinDist[idx] = rMinDist[last];
            rMaxDist[idx] = rMaxDist[last];
            rFade[idx] = rFade[last];
            rHeapIdx[idx] = rHeapIdx[last];
            rFirstVertex[idx] = rFirstVertex[last];
            rVertCount[idx] = rVertCount[last];
            rVertBytes[idx] = rVertBytes[last];
            rAlloc[idx] = rAlloc[last];
            Long2IntOpenHashMap movedMap = slotMaps[rModSlot[idx]];
            if (movedMap != null) {
                movedMap.put(rId[idx], idx);
            }
        }
        rAlloc[last] = null;
    }

    private void clearAllRegionsDeferred() {
        for (int i = 0; i < regionCount; i++) {
            deferFreeRegionAlloc(i);
        }
        for (int s = 0; s < slotMaps.length; s++) {
            if (slotMaps[s] != null) {
                slotMaps[s].clear();
            }
        }
        regionCount = 0;
        lodUsedBytes = 0L;
    }

    private void clearAllRegionsImmediate() {
        Arrays.fill(rAlloc, 0, regionCount, null);
        for (int s = 0; s < slotMaps.length; s++) {
            if (slotMaps[s] != null) {
                slotMaps[s].clear();
            }
        }
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            deferredFrees.get(i).clear();
        }
        regionCount = 0;
        lodUsedBytes = 0L;
        deferredFreeBytes = 0L;
    }

    private void ensureRegionCapacity(int needed) {
        if (needed <= regionCap) {
            return;
        }
        int next = regionCap == 0 ? INITIAL_REGION_CAP : Math.min(LodBridgeCodec.MAX_REGIONS, regionCap * 2);
        while (next < needed) {
            next = Math.min(LodBridgeCodec.MAX_REGIONS, next * 2);
        }
        rModSlot = Arrays.copyOf(rModSlot, next);
        rId = Arrays.copyOf(rId, next);
        rDim = Arrays.copyOf(rDim, next);
        rPass = Arrays.copyOf(rPass, next);
        rFormat = Arrays.copyOf(rFormat, next);
        rLodLevel = Arrays.copyOf(rLodLevel, next);
        rFlags = Arrays.copyOf(rFlags, next);
        rOriginX = Arrays.copyOf(rOriginX, next);
        rOriginY = Arrays.copyOf(rOriginY, next);
        rOriginZ = Arrays.copyOf(rOriginZ, next);
        rScaleXz = Arrays.copyOf(rScaleXz, next);
        rScaleY = Arrays.copyOf(rScaleY, next);
        rMinX = Arrays.copyOf(rMinX, next);
        rMinY = Arrays.copyOf(rMinY, next);
        rMinZ = Arrays.copyOf(rMinZ, next);
        rMaxX = Arrays.copyOf(rMaxX, next);
        rMaxY = Arrays.copyOf(rMaxY, next);
        rMaxZ = Arrays.copyOf(rMaxZ, next);
        rMinDist = Arrays.copyOf(rMinDist, next);
        rMaxDist = Arrays.copyOf(rMaxDist, next);
        rFade = Arrays.copyOf(rFade, next);
        rHeapIdx = Arrays.copyOf(rHeapIdx, next);
        rFirstVertex = Arrays.copyOf(rFirstVertex, next);
        rVertCount = Arrays.copyOf(rVertCount, next);
        rVertBytes = Arrays.copyOf(rVertBytes, next);
        rAlloc = Arrays.copyOf(rAlloc, next);
        regionCap = next;
    }

    // -------------------------------------------------------------------------
    // CPU frustum culling, distance band, and bucketing
    // -------------------------------------------------------------------------

    /**
     * Extracts 6 unnormalized Gribb-Hartmann frustum planes ({@code a*x + b*y + c*z + d >= 0} inside)
     * from a camera-relative column-major {@code viewProj} matrix into {@code out24[0..24)}.
     *
     * <p>Works identically for reversed-Z and infinite-far projections (no division by zero when
     * the far plane normal is zero).
     */
    public static void extractFrustumPlanes(Matrix4fc m, boolean zZeroToOne, float[] out24) {
        // Left: row3 + row0
        out24[0] = m.m03() + m.m00();
        out24[1] = m.m13() + m.m10();
        out24[2] = m.m23() + m.m20();
        out24[3] = m.m33() + m.m30();
        // Right: row3 - row0
        out24[4] = m.m03() - m.m00();
        out24[5] = m.m13() - m.m10();
        out24[6] = m.m23() - m.m20();
        out24[7] = m.m33() - m.m30();
        // Bottom: row3 + row1
        out24[8] = m.m03() + m.m01();
        out24[9] = m.m13() + m.m11();
        out24[10] = m.m23() + m.m21();
        out24[11] = m.m33() + m.m31();
        // Top: row3 - row1
        out24[12] = m.m03() - m.m01();
        out24[13] = m.m13() - m.m11();
        out24[14] = m.m23() - m.m21();
        out24[15] = m.m33() - m.m31();
        // z >= 0 (reversed-Z far) or z >= -w
        if (zZeroToOne) {
            out24[16] = m.m02();
            out24[17] = m.m12();
            out24[18] = m.m22();
            out24[19] = m.m32();
        } else {
            out24[16] = m.m03() + m.m02();
            out24[17] = m.m13() + m.m12();
            out24[18] = m.m23() + m.m22();
            out24[19] = m.m33() + m.m32();
        }
        // z <= w (reversed-Z near)
        out24[20] = m.m03() - m.m02();
        out24[21] = m.m13() - m.m12();
        out24[22] = m.m23() - m.m22();
        out24[23] = m.m33() - m.m32();
    }

    /** Returns {@code true} when a camera-relative AABB is not completely outside any of the 6 planes. */
    public static boolean isAabbInFrustum(
        float[] planes24, float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) {
        for (int p = 0; p < 24; p += 4) {
            float a = planes24[p];
            float b = planes24[p + 1];
            float c = planes24[p + 2];
            float d = planes24[p + 3];
            float px = a >= 0.0f ? maxX : minX;
            float py = b >= 0.0f ? maxY : minY;
            float pz = c >= 0.0f ? maxZ : minZ;
            if (a * px + b * py + c * pz + d < 0.0f) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} when the camera-relative AABB overlaps the {@code [minDist, maxDist]}
     * distance band ({@code 0.0f} = unbounded). Evaluated in {@code double} to prevent overflow
     * at 30M-block coordinates.
     */
    public static boolean isAabbInDistanceBand(
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        float minDist, float maxDist
    ) {
        if (maxDist > 0.0f) {
            double cx = minX > 0.0 ? minX : (maxX < 0.0 ? maxX : 0.0);
            double cy = minY > 0.0 ? minY : (maxY < 0.0 ? maxY : 0.0);
            double cz = minZ > 0.0 ? minZ : (maxZ < 0.0 ? maxZ : 0.0);
            double md = maxDist;
            if (cx * cx + cy * cy + cz * cz > md * md) {
                return false;
            }
        }
        if (minDist > 0.0f) {
            double fx = Math.max(Math.abs(minX), Math.abs(maxX));
            double fy = Math.max(Math.abs(minY), Math.abs(maxY));
            double fz = Math.max(Math.abs(minZ), Math.abs(maxZ));
            double md = minDist;
            if (fx * fx + fy * fy + fz * fz < md * md) {
                return false;
            }
        }
        return true;
    }

    /** Writes one 32-byte per-region instance record at {@code dst}'s current position (little-endian). */
    public static void putInstance32(
        ByteBuffer dst,
        double originX, double originY, double originZ,
        double camX, double camY, double camZ,
        float scaleXz, float scaleY, int lodLevel, float fade, int flags
    ) {
        dst.putFloat((float) (originX - camX));
        dst.putFloat((float) (originY - camY));
        dst.putFloat((float) (originZ - camZ));
        dst.putFloat(scaleXz);
        dst.putInt(Float.floatToRawIntBits(scaleY));
        dst.putInt(Float.floatToRawIntBits((float) (lodLevel & 0xFF)));
        dst.putInt(Float.floatToRawIntBits(fade));
        dst.putInt(flags);
    }

    /** Fills {@code dst} with {@code quadCount * 6} sequential {@code u32} quad indices ({@code 0,1,2,2,3,0}). */
    public static void fillSequentialQuadIndices(ByteBuffer dst, int quadCount) {
        for (int q = 0; q < quadCount; q++) {
            int base = q << 2;
            dst.putInt(base);
            dst.putInt(base + 1);
            dst.putInt(base + 2);
            dst.putInt(base + 2);
            dst.putInt(base + 3);
            dst.putInt(base);
        }
    }

    /** Culls and counting-sorts live regions into {@code (variant, format, heap)} buckets; returns max quads. */
    int cullAndBucket(
        int activeDim, double camX, double camY, double camZ, Matrix4fc viewProj, boolean zZeroToOne
    ) {
        int heapCnt = heaps.size();
        preparedHeapCount = heapCnt;
        preparedVisCount = 0;
        preparedOpaqueCount = 0;
        preparedTranslucentCount = 0;
        if (regionCount == 0 || heapCnt == 0) {
            return 0;
        }
        extractFrustumPlanes(viewProj, zZeroToOne, frustumPlanes);
        int totalBuckets = VARIANT_COUNT * FORMAT_COUNT * heapCnt;
        if (bucketCounts.length < totalBuckets) {
            bucketCounts = new int[totalBuckets];
            bucketStarts = new int[totalBuckets];
            bucketCursor = new int[totalBuckets];
            bucketIndirectOff = new long[totalBuckets];
        } else {
            Arrays.fill(bucketCounts, 0, totalBuckets, 0);
        }
        if (visRegion.length < regionCount) {
            int n = Math.max(regionCap, regionCount);
            visRegion = new int[n];
            visBucket = new int[n];
            visRelX = new float[n];
            visRelY = new float[n];
            visRelZ = new float[n];
            sortedOrder = new int[n];
        }

        int vis = 0;
        int opq = 0;
        int trn = 0;
        int maxQuads = 0;
        for (int i = 0; i < regionCount; i++) {
            if (rDim[i] != activeDim) {
                continue;
            }
            int fl = rFlags[i] & 0xFF;
            if ((fl & LodBridgeCodec.FLAG_HIDDEN) != 0) {
                continue;
            }
            float fade = rFade[i];
            if (fade <= 0.0f || rVertCount[i] <= 0) {
                continue;
            }
            double ox = rOriginX[i] - camX;
            double oy = rOriginY[i] - camY;
            double oz = rOriginZ[i] - camZ;
            double bx0 = ox + rMinX[i];
            double by0 = oy + rMinY[i];
            double bz0 = oz + rMinZ[i];
            double bx1 = ox + rMaxX[i];
            double by1 = oy + rMaxY[i];
            double bz1 = oz + rMaxZ[i];
            if (!isAabbInDistanceBand(bx0, by0, bz0, bx1, by1, bz1, rMinDist[i], rMaxDist[i])) {
                continue;
            }
            if (!isAabbInFrustum(
                frustumPlanes, (float) bx0, (float) by0, (float) bz0, (float) bx1, (float) by1, (float) bz1)) {
                continue;
            }
            int pass = rPass[i] & 0xFF;
            int dbl = (fl & LodBridgeCodec.FLAG_DOUBLE_SIDED) != 0 ? 1 : 0;
            int variant;
            if (pass == LodBridgeCodec.PASS_OPAQUE) {
                variant = (fade < OPAQUE_DITHER_THRESHOLD ? VAR_OPAQUE_DITHER_CULL : VAR_OPAQUE_CULL) + dbl;
                opq++;
            } else {
                variant = VAR_TRANS_CULL + dbl;
                trn++;
            }
            int fmt = rFormat[i] & 0xFF;
            if (fmt == LodBridgeCodec.FMT_QUAD_V16) {
                int q = rVertCount[i] >>> 2;
                if (q > maxQuads) {
                    maxQuads = q;
                }
            }
            int bucket = (variant * FORMAT_COUNT + fmt) * heapCnt + rHeapIdx[i];
            visRegion[vis] = i;
            visBucket[vis] = bucket;
            visRelX[vis] = (float) ox;
            visRelY[vis] = (float) oy;
            visRelZ[vis] = (float) oz;
            bucketCounts[bucket]++;
            vis++;
        }

        if (vis == 0) {
            return 0;
        }
        int sum = 0;
        for (int b = 0; b < totalBuckets; b++) {
            bucketStarts[b] = sum;
            bucketCursor[b] = sum;
            sum += bucketCounts[b];
        }
        for (int v = 0; v < vis; v++) {
            int b = visBucket[v];
            sortedOrder[bucketCursor[b]++] = v;
        }
        preparedVisCount = vis;
        preparedOpaqueCount = opq;
        preparedTranslucentCount = trn;
        return maxQuads;
    }

    // -------------------------------------------------------------------------
    // GPU buffer uploads & lazy pipeline compilation
    // -------------------------------------------------------------------------

    private void ensureQuadIbo(GpuDevice device, CommandEncoder encoder, int neededQuads) {
        if (quadIbo != null && !quadIbo.isClosed() && quadIboQuads >= neededQuads) {
            return;
        }
        int nextQuads = Math.max(INITIAL_QUAD_IBO_QUADS, quadIboQuads == 0 ? INITIAL_QUAD_IBO_QUADS : quadIboQuads * 2);
        while (nextQuads < neededQuads && nextQuads < MAX_QUAD_IBO_QUADS) {
            nextQuads = Math.min(MAX_QUAD_IBO_QUADS, nextQuads * 2);
        }
        if (nextQuads < neededQuads) {
            nextQuads = neededQuads;
        }
        int bytes = nextQuads * 6 * Integer.BYTES;
        ByteBuffer data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
        fillSequentialQuadIndices(data, nextQuads);
        data.flip();
        GpuBuffer fresh = device.createBuffer(
            () -> "marrow_lod_quad_ibo",
            GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
            bytes
        );
        encoder.writeToBuffer(fresh.slice(0L, bytes), data);
        if (quadIbo != null) {
            retireBuffer(quadIbo);
        }
        quadIbo = fresh;
        quadIboQuads = nextQuads;
    }

    private void uploadFrameBuffers(GpuDevice device, CommandEncoder encoder, FogData fog, boolean useMdi) {
        int vis = preparedVisCount;
        int instBytes = vis * INSTANCE_STRIDE;
        if (instanceScratch == null || instanceScratch.capacity() < instBytes) {
            int cap = Math.max(INITIAL_INSTANCE_CAP * INSTANCE_STRIDE, Integer.highestOneBit(Math.max(1, instBytes - 1)) << 1);
            instanceScratch = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
        }
        instanceScratch.clear();
        for (int k = 0; k < vis; k++) {
            int v = sortedOrder[k];
            int ri = visRegion[v];
            instanceScratch.putFloat(visRelX[v]);
            instanceScratch.putFloat(visRelY[v]);
            instanceScratch.putFloat(visRelZ[v]);
            instanceScratch.putFloat(rScaleXz[ri]);
            instanceScratch.putInt(Float.floatToRawIntBits(rScaleY[ri]));
            instanceScratch.putInt(Float.floatToRawIntBits((float) (rLodLevel[ri] & 0xFF)));
            instanceScratch.putInt(Float.floatToRawIntBits(rFade[ri]));
            instanceScratch.putInt(rFlags[ri] & 0xFF);
        }
        instanceScratch.flip();
        GpuBuffer instBuf = ensureRingBuffer(
            device, instanceBufs, frameSlot, instBytes,
            INITIAL_INSTANCE_CAP * INSTANCE_STRIDE,
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
            "marrow_lod_inst_"
        );
        encoder.writeToBuffer(instBuf.slice(0L, instBytes), instanceScratch);

        if (useMdi) {
            int maxIndBytes = vis * RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
            if (indirectScratch == null || indirectScratch.capacity() < maxIndBytes) {
                int cap = Math.max(
                    INITIAL_INSTANCE_CAP * RenderPass.INDIRECT_INDEXED_DRAW_SIZE,
                    Integer.highestOneBit(Math.max(1, maxIndBytes - 1)) << 1
                );
                indirectScratch = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
            }
            indirectScratch.clear();
            int heapCnt = preparedHeapCount;
            for (int variant = 0; variant < VARIANT_COUNT; variant++) {
                for (int fmt = 0; fmt < FORMAT_COUNT; fmt++) {
                    boolean isQuad = fmt == LodBridgeCodec.FMT_QUAD_V16;
                    int baseBucket = (variant * FORMAT_COUNT + fmt) * heapCnt;
                    for (int h = 0; h < heapCnt; h++) {
                        int b = baseBucket + h;
                        int cnt = bucketCounts[b];
                        if (cnt <= 0) {
                            continue;
                        }
                        bucketIndirectOff[b] = indirectScratch.position();
                        int start = bucketStarts[b];
                        for (int k = start; k < start + cnt; k++) {
                            int ri = visRegion[sortedOrder[k]];
                            int vc = rVertCount[ri];
                            int fv = rFirstVertex[ri];
                            if (isQuad) {
                                // VkDrawIndexedIndirectCommand (20 B) / MTLDrawIndexedPrimitivesIndirectArguments
                                indirectScratch.putInt((vc >>> 2) * 6);
                                indirectScratch.putInt(1);
                                indirectScratch.putInt(0);
                                indirectScratch.putInt(fv);
                                indirectScratch.putInt(k);
                            } else {
                                // VkDrawIndirectCommand (16 B) / MTLDrawPrimitivesIndirectArguments
                                indirectScratch.putInt(vc);
                                indirectScratch.putInt(1);
                                indirectScratch.putInt(fv);
                                indirectScratch.putInt(k);
                            }
                        }
                    }
                }
            }
            int indBytes = indirectScratch.position();
            indirectScratch.flip();
            if (indBytes > 0) {
                GpuBuffer indBuf = ensureRingBuffer(
                    device, indirectBufs, frameSlot, indBytes,
                    INITIAL_INSTANCE_CAP * RenderPass.INDIRECT_INDEXED_DRAW_SIZE,
                    GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_COPY_DST,
                    "marrow_lod_ind_"
                );
                encoder.writeToBuffer(indBuf.slice(0L, indBytes), indirectScratch);
            }
        }

        if (frameUboScratch == null) {
            frameUboScratch = ByteBuffer.allocateDirect(FRAME_UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        }
        frameUboScratch.clear();
        viewProjScratch.get(mat16Scratch);
        for (int i = 0; i < 16; i++) {
            frameUboScratch.putFloat(mat16Scratch[i]);
        }
        if (fog != null && fog.color != null) {
            frameUboScratch.putFloat(fog.color.x);
            frameUboScratch.putFloat(fog.color.y);
            frameUboScratch.putFloat(fog.color.z);
            frameUboScratch.putFloat(fog.color.w);
        } else {
            frameUboScratch.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
        }
        if (fog != null) {
            frameUboScratch.putFloat(fog.environmentalStart);
            frameUboScratch.putFloat(fog.environmentalEnd);
            frameUboScratch.putFloat(fog.renderDistanceStart);
            frameUboScratch.putFloat(fog.renderDistanceEnd);
        } else {
            frameUboScratch.putFloat(Float.MAX_VALUE).putFloat(Float.MAX_VALUE)
                .putFloat(Float.MAX_VALUE).putFloat(Float.MAX_VALUE);
        }
        // Exact vanilla Minecraft cardinal face shading: (up, down, north/south Z, east/west X).
        frameUboScratch.putFloat(1.0f).putFloat(0.5f).putFloat(0.8f).putFloat(0.6f);
        // miscParams: (skyEnd, cloudEnd, 0, 0).
        frameUboScratch.putFloat(fog != null ? fog.skyEnd : Float.MAX_VALUE);
        frameUboScratch.putFloat(fog != null ? fog.cloudEnd : Float.MAX_VALUE);
        frameUboScratch.putFloat(0.0f).putFloat(0.0f);
        frameUboScratch.flip();

        GpuBuffer ubo = ensureRingBuffer(
            device, frameUbos, frameSlot, FRAME_UBO_BYTES, FRAME_UBO_BYTES,
            GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
            "marrow_lod_ubo_"
        );
        encoder.writeToBuffer(ubo.slice(0L, FRAME_UBO_BYTES), frameUboScratch);
    }

    private GpuBuffer ensureRingBuffer(
        GpuDevice device, GpuBuffer[] ring, int slot, int neededBytes, int minBytes, int usage, String prefix
    ) {
        GpuBuffer cur = ring[slot];
        if (cur != null && !cur.isClosed() && cur.size() >= neededBytes) {
            return cur;
        }
        long next = Math.max(minBytes, cur != null ? cur.size() * 2L : minBytes);
        while (next < neededBytes) {
            next *= 2L;
        }
        final int s = slot;
        GpuBuffer fresh = device.createBuffer(() -> prefix + s, usage, next);
        if (cur != null) {
            retireBuffer(cur);
        }
        ring[slot] = fresh;
        return fresh;
    }

    private CompiledRenderPipeline getOrCompilePipeline(
        GpuDevice device, RenderPassLayout.Subpass subpass, int variant
    ) {
        CompiledRenderPipeline cached = pipelines[variant];
        if (cached != null) {
            return cached;
        }
        boolean translucent = variant >= VAR_TRANS_CULL;
        boolean dither = variant == VAR_OPAQUE_DITHER_CULL || variant == VAR_OPAQUE_DITHER_DOUBLE;
        boolean doubleSided = (variant & 1) != 0;
        String name = "marrow:lod_v16_"
            + (translucent ? "trans" : (dither ? "dither" : "opaque"))
            + (doubleSided ? "_ds" : "");
        byte[] fragBytes = dither ? lodV16DitherFragSpv() : lodV16FragSpv();
        try (SpvModule vs = RenderpearlWorldBridge.createSpvModule(
                 device, "marrow:lod_v16.vert", lodV16VertSpv(), ShaderType.VERTEX, "main");
             SpvModule fs = RenderpearlWorldBridge.createSpvModule(
                 device, dither ? "marrow:lod_v16_dither.frag" : "marrow:lod_v16.frag",
                 fragBytes, ShaderType.FRAGMENT, "main")) {
            List<CreateInfo.VertexBuffer> vbs = List.of(
                new CreateInfo.VertexBuffer(0, VERTEX_STRIDE, 0),
                new CreateInfo.VertexBuffer(1, INSTANCE_STRIDE, 1)
            );
            List<CreateInfo.AttribBinding> vas = List.of(
                new CreateInfo.AttribBinding(0, 0, 0, GpuFormat.RGBA32_UINT),
                new CreateInfo.AttribBinding(1, 1, 0, GpuFormat.RGBA32_FLOAT),
                new CreateInfo.AttribBinding(1, 2, 16, GpuFormat.RGBA32_UINT)
            );
            List<CreateInfo.Uniform> unis = List.of(
                new CreateInfo.Uniform(UNIFORM_FRAME, 0, 0, UniformType.UNIFORM_BUFFER, null),
                new CreateInfo.Uniform(UNIFORM_LIGHTMAP, 0, 1, UniformType.COMBINED_IMAGE_SAMPLER, null)
            );
            DepthStencilState ds = new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, !translucent);
            ColorTargetState ct = translucent
                ? new ColorTargetState(BlendFunction.TRANSLUCENT)
                : ColorTargetState.DEFAULT;
            CreateInfo ci = new CreateInfo(
                name, List.of(vs, fs), vbs, vas, unis, 0, ds,
                PolygonMode.FILL, !doubleSided, List.of(ct), PrimitiveTopology.TRIANGLES, subpass
            );
            CompiledRenderPipeline compiled = device.compilePipeline(ci).finishCompile();
            pipelines[variant] = compiled;
            return compiled;
        } catch (ShaderCompileException | RuntimeException ex) {
            compileFailed = true;
            if (!warnedCompileFail) {
                warnedCompileFail = true;
                System.err.println("[Marrow] WARN: LOD_PIPELINE_COMPILE_FAIL (" + name + "): " + ex);
            }
            return null;
        }
    }

    private void closePipelines() {
        for (int i = 0; i < pipelines.length; i++) {
            CompiledRenderPipeline p = pipelines[i];
            if (p != null) {
                if (!p.isClosed()) {
                    p.close();
                }
                pipelines[i] = null;
            }
        }
        pipelineSubpass = null;
    }

    private void closeGpuResources() {
        closePipelines();
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            ArrayList<GpuBuffer> bufs = deferredBuffers.get(i);
            for (int j = 0; j < bufs.size(); j++) {
                GpuBuffer b = bufs.get(j);
                if (b != null && !b.isClosed()) {
                    b.close();
                }
            }
            bufs.clear();
            closeBuf(instanceBufs, i);
            closeBuf(indirectBufs, i);
            closeBuf(frameUbos, i);
        }
        deferredBufferBytes = 0L;
        if (quadIbo != null && !quadIbo.isClosed()) {
            quadIbo.close();
        }
        quadIbo = null;
        quadIboQuads = 0;
        for (int i = 0; i < heaps.size(); i++) {
            LodHeap h = heaps.get(i);
            if (h != null && h.buffer != null && !h.buffer.isClosed()) {
                h.buffer.close();
            }
        }
        heaps.clear();
        totalHeapBytes = 0L;
    }

    private static void closeBuf(GpuBuffer[] ring, int idx) {
        GpuBuffer b = ring[idx];
        if (b != null && !b.isClosed()) {
            b.close();
        }
        ring[idx] = null;
    }

    // -------------------------------------------------------------------------
    // Throttled VRAM query & MGM1 publishing
    // -------------------------------------------------------------------------

    private void refreshDeviceMemory(boolean force) {
        long now = System.nanoTime();
        if (!force && hasMemQuery && (now - lastMemQueryNs) < MEM_QUERY_INTERVAL_NS) {
            return;
        }
        lastMemQueryNs = now;
        hasMemQuery = true;
        boolean ok = false;
        try {
            if (RenderpearlVulkanAccel.activeDevice() != null) {
                ok = RenderpearlVulkanAccel.queryMemoryInfo(memQueryScratch);
            } else {
                ok = MetalBackend.queryMemoryInfo(memQueryScratch);
            }
        } catch (RuntimeException | UnsatisfiedLinkError ex) {
            ok = false;
        }
        if (ok) {
            deviceBudgetBytes = memQueryScratch[0];
            deviceUsedBytes = memQueryScratch[1];
            deviceMemFlags = (int) memQueryScratch[2];
        } else {
            deviceBudgetBytes = 0L;
            deviceUsedBytes = 0L;
            deviceMemFlags = 0;
        }
        lodBudgetBytes = LodBridgeCodec.computeLodBudgetBytes(deviceBudgetBytes, maxVramOverrideProp);
    }

    long marrowUsedBytes() {
        long total = totalHeapBytes + deferredBufferBytes;
        if (quadIbo != null && !quadIbo.isClosed()) {
            total += quadIbo.size();
        }
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            if (instanceBufs[i] != null && !instanceBufs[i].isClosed()) total += instanceBufs[i].size();
            if (indirectBufs[i] != null && !indirectBufs[i].isClosed()) total += indirectBufs[i].size();
            if (frameUbos[i] != null && !frameUbos[i].isClosed()) total += frameUbos[i].size();
        }
        return total;
    }

    private void publishMemInfoIfChanged(HostCoreRuntime runtime, boolean forceEpoch) {
        long pending = runtime.lodCmdRingUsedBytes() + (stalledCmd != null ? stalledCmdLen : 0L);
        int len = LodBridgeCodec.encodeMemInfo(
            memInfoBuf, 0,
            worldEpoch,
            deviceBudgetBytes,
            deviceUsedBytes,
            lodBudgetBytes,
            lodUsedBytes,
            0L, // Blood fills calling mod's mod_used_bytes per slot.
            marrowUsedBytes(),
            pending,
            uploadBudgetPerFrame,
            regionCount,
            lastRegionsDrawn,
            lastTrisDrawn,
            deviceMemFlags
        );
        if (len <= 0) {
            return;
        }
        if (!forceEpoch && hasPublishedMemInfo && Arrays.equals(memInfoBuf, lastPublishedMemInfo)) {
            return;
        }
        boolean pushed = runtime.publishGpuMetaRecord(memInfoBuf, 0, len);
        if (!pushed && forceEpoch) {
            runtime.clearGpuMetaRing();
            pushed = runtime.publishGpuMetaRecord(memInfoBuf, 0, len);
        }
        if (pushed) {
            System.arraycopy(memInfoBuf, 0, lastPublishedMemInfo, 0, len);
            hasPublishedMemInfo = true;
        }
    }

    private void ensurePollScratch(int needed) {
        if (pollScratch.length >= needed) {
            return;
        }
        int next = Math.max(INITIAL_POLL_SCRATCH_BYTES, pollScratch.length == 0 ? INITIAL_POLL_SCRATCH_BYTES : pollScratch.length * 2);
        while (next < needed && next < LodBridgeCodec.MAX_MLD1_RECORD_BYTES) {
            next = Math.min(LodBridgeCodec.MAX_MLD1_RECORD_BYTES, next * 2);
        }
        pollScratch = new byte[Math.max(next, needed)];
    }

    private ByteBuffer ensureUploadDirect(int needed) {
        if (uploadDirect != null && uploadDirect.capacity() >= needed) {
            return uploadDirect;
        }
        int next = uploadDirect == null ? INITIAL_POLL_SCRATCH_BYTES : uploadDirect.capacity() * 2;
        while (next < needed && next < LodBridgeCodec.MAX_UPSERT_BYTES) {
            next = Math.min(LodBridgeCodec.MAX_UPSERT_BYTES, next * 2);
        }
        uploadDirect = ByteBuffer.allocateDirect(Math.max(next, needed)).order(ByteOrder.LITTLE_ENDIAN);
        return uploadDirect;
    }

    private void warnAllocFail(String msg) {
        if (!warnedAllocFail) {
            warnedAllocFail = true;
            System.err.println("[Marrow] WARN: LOD_ALLOC_FAIL: " + msg);
        }
    }

    private void warnBadRecord(String msg) {
        if (!warnedBadRecord) {
            warnedBadRecord = true;
            System.err.println("[Marrow] WARN: LOD_BAD_RECORD: " + msg);
        }
    }

    // -------------------------------------------------------------------------
    // Package-private inspection helpers for unit tests
    // -------------------------------------------------------------------------

    void setLodBudgetForTest(long bytes) { this.lodBudgetBytes = bytes; }
    int regionCountForTest() { return regionCount; }
    long lodUsedBytesForTest() { return lodUsedBytes; }
    long deferredFreeBytesForTest() { return deferredFreeBytes; }
    int heapCountForTest() {
        int n = 0;
        for (int i = 0; i < heaps.size(); i++) {
            if (heaps.get(i) != null && !heaps.get(i).retired) n++;
        }
        return n;
    }
    int worldEpochForTest() { return worldEpoch; }
    int preparedVisCountForTest() { return preparedVisCount; }
    int preparedOpaqueCountForTest() { return preparedOpaqueCount; }
    int preparedTranslucentCountForTest() { return preparedTranslucentCount; }
    boolean hasStalledCmdForTest() { return stalledCmd != null; }
    int firstVertexForTest(int modSlot, long id) {
        Long2IntOpenHashMap m = slotMaps[modSlot];
        int idx = m != null ? m.get(id) : -1;
        return idx >= 0 ? rFirstVertex[idx] : -1;
    }
    float fadeForTest(int modSlot, long id) {
        Long2IntOpenHashMap m = slotMaps[modSlot];
        int idx = m != null ? m.get(id) : -1;
        return idx >= 0 ? rFade[idx] : -1.0f;
    }
    int flagsForTest(int modSlot, long id) {
        Long2IntOpenHashMap m = slotMaps[modSlot];
        int idx = m != null ? m.get(id) : -1;
        return idx >= 0 ? (rFlags[idx] & 0xFF) : -1;
    }
    int bucketCountForTest(int variant, int fmt, int heapIdx) {
        if (heapIdx < 0 || heapIdx >= preparedHeapCount) return 0;
        return bucketCounts[(variant * FORMAT_COUNT + fmt) * preparedHeapCount + heapIdx];
    }
    float sortedRelXForTest(int k) { return visRelX[sortedOrder[k]]; }
    float sortedRelYForTest(int k) { return visRelY[sortedOrder[k]]; }
    float sortedRelZForTest(int k) { return visRelZ[sortedOrder[k]]; }
}