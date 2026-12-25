package com.marrow.mc264;

import com.marrow.mc264.Passes.Target;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * Draws the lights of the SDK's {@code Gpu.light_draw}: glowing shapes that light the surfaces and
 * the air around them, with shadows from blocks and from what is on the screen.
 *
 * <p>One frame, with the shaders of {@link LightShaders}:
 * <pre>
 *   trace    half size  light with and without shadows, one random ray for each light
 *   draw     full size  light without shadows, and the shapes
 *   history  half size  shadowed / full, joined with the last frames
 *   smooth   half size  twice, along surfaces only
 *   blend    full size  onto the game's picture
 * </pre>
 *
 * <p>Runs after the world and before the hand, on the render thread only. Nothing exists before the
 * first light, and the textures go away again after {@link #IDLE_FRAMES} without one.
 */
final class LightPass implements AutoCloseable {
    /** Bytes of one light, {@code runtime.LIGHT_PACKED_BYTES}. */
    static final int LIGHT_BYTES = 96;
    /** {@code marrow.LIGHTS_MAX}. */
    static final int MAX_LIGHTS = 256;
    /** Frames without lights after which the textures are freed. */
    private static final int IDLE_FRAMES = 1200;
    /** Lights of the SDK's shape {@code Lens}, and how many of them bend one picture. */
    static final int LENS = 4;
    private static final int MAX_LENSES = 4;

    /** {@code marrow.LIGHT_*} flag bits packed with the shape byte into word 23 ({@code v5.w}). */
    static final int FLAG_PIXEL = 1 << 8;
    static final int FLAG_NO_SHADOW = 1 << 9;
    static final int FLAG_EVEN_FADE = 1 << 10;
    static final int FLAG_CALM = 1 << 11;
    static final int FLAG_SOFT_EDGE = 1 << 12;
    static final int FLAG_CONTACT = 1 << 13;
    static final int FLAG_JOIN = 1 << 14;
    static final int FLAG_NATURAL = FLAG_EVEN_FADE | FLAG_CALM | FLAG_CONTACT;
    static final int TAPER_SHIFT = 16;
    static final int TAPER_MASK = 0xFF << TAPER_SHIFT;
    /** Extended option bits that route a light to the {@code LIGHT_EXT} {@code draw} variant. */
    static final int EXT_MASK =
        FLAG_EVEN_FADE | FLAG_CALM | FLAG_SOFT_EDGE | FLAG_CONTACT | FLAG_JOIN | TAPER_MASK;
    /** {@link #classifyDrawBatches} bit: at least one light uses the fast {@code draw} variant. */
    static final int BATCH_FAST = 1;
    /** {@link #classifyDrawBatches} bit: at least one light uses the extended {@code draw_ext} variant. */
    static final int BATCH_EXT = 2;
    /** Maximum packed {@code shape | flags} value representable exactly in an IEEE-754 {@code float}. */
    static final int PACKED_BITS_MASK = 0x00FF_FFFF;

    private static final int HEAD_BYTES = 288;
    private static final int UBO_BYTES = HEAD_BYTES + MAX_LIGHTS * LIGHT_BYTES;
    /** Sections on each side of the block grid; 64 blocks, one bit each, as 128 x 64 RGBA8 pixels. */
    private static final int GRID = 4;
    private static final int GRID_SECTIONS = GRID * GRID * GRID;
    private static final int GRID_BYTES = 32768;
    private static final int GRID_WIDTH = 128;
    private static final int GRID_HEIGHT = 64;
    /** Sections read again each frame, so a changed block is seen within 16 frames. */
    private static final int GRID_REFRESH = 4;
    /** Moving further than this in one frame is a teleport. */
    private static final double MAX_MOVE = 8.0;

    private static final Vector4fc ZERO = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    private static final GpuFormat HDR = GpuFormat.RGBA16_FLOAT;
    private static final RenderPassLayout FULL = RenderPassLayout.simple("Marrow light", HDR, HDR, HDR);
    private static final RenderPassLayout TRACE = RenderPassLayout.simple("Marrow light trace", HDR, HDR);
    private static final RenderPassLayout RATIO = RenderPassLayout.simple("Marrow light shadow", HDR);
    private static final RenderPassLayout SCREEN = RenderPassLayout.simple("Marrow light blend", GpuFormat.RGBA8_UNORM);

    private final GpuDevice device;
    private final MappableRingBuffer frameData;
    private final Passes passes = new Passes("light", "LightUbo");
    /** Separate group so {@link #drawExt} compiles in the background without blocking plain lights. */
    private final Passes extPasses = new Passes("light", "LightUbo");
    private final Passes.Pass trace;
    private final Passes.Pass draw;
    private final Passes.Pass drawExt;
    private final Passes.Pass history;
    private final Passes.Pass smoothNear;
    private final Passes.Pass smoothFar;
    private final Passes.Pass blend;

    /** The lights of this frame, {@link #LIGHT_BYTES} each; the owner of the array fills it. */
    private final byte[] lights;
    private final ByteBuffer lightData;

    private final Target blocks;
    private final ByteBuffer blockBits = ByteBuffer.allocateDirect(GRID_BYTES).order(ByteOrder.nativeOrder());
    private final int[] gridAt = new int[3];
    private ClientLevel gridLevel;
    private int gridNext;
    // Start dirty so an all-air or unloaded first grid still overwrites uninitialized GPU memory.
    private boolean gridChanged = true;

    private int width;
    private int height;
    private Target picture;
    private final Target[] full = new Target[3];
    private final Target[] traced = new Target[2];
    /** Two that take turns for the history, two for smoothing. */
    private final Target[] ratio = new Target[4];
    private RenderPassDescriptor toTraced;
    private RenderPassDescriptor toFull;
    private final RenderPassDescriptor[] toRatio = new RenderPassDescriptor[4];
    private RenderPassDescriptor toScreen;
    private GpuTextureView screen;

    private final float[] lenses = new float[MAX_LENSES];
    private int turn;
    private int frame;
    private int idle;
    private boolean past;
    private Vec3 lastCamera = Vec3.ZERO;
    private final Matrix4f lastView = new Matrix4f();
    private final Matrix4f clip = new Matrix4f();
    private final Matrix4f scratch = new Matrix4f();

    /** @param lights the array that {@link #draw} reads, for {@link #MAX_LIGHTS} */
    LightPass(byte[] lights) {
        this.lights = lights;
        lightData = ByteBuffer.wrap(lights).order(ByteOrder.LITTLE_ENDIAN);
        device = RenderSystem.getDevice();
        MappableRingBuffer ring = null;
        Target blockTex = null;
        try {
            ring = new MappableRingBuffer(
                () -> "Marrow lights", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, UBO_BYTES);
            blockTex = new Target("light blocks", GpuFormat.RGBA8_UNORM, GRID_WIDTH, GRID_HEIGHT, false);
            String lamp = LightShaders.UBO + LightShaders.SCENE + LightShaders.LAMP;
            String scene = LightShaders.UBO + LightShaders.SCENE;
            String lightVertex = LightShaders.GLARE + LightShaders.LIGHT_VERTEX;
            String screenVertex = LightShaders.UBO + LightShaders.SCREEN_VERTEX;
            String drawVertex = LightShaders.UBO + "const bool ONLY_LIT = false;\n" + lightVertex;
            String drawFragment = lamp + LightShaders.GLARE + LightShaders.DRAW;
            trace = passes.compile("trace", TRACE, LightShaders.UBO + "const bool ONLY_LIT = true;\n" + lightVertex, lamp + LightShaders.TRACE, true, null, 0, "uDepth", "uBlocks");
            draw = passes.compile("draw", FULL, drawVertex, drawFragment, true, null, 0, "uDepth");
            // Start compiling draw_ext up front on the background executor to avoid a mid-game
            // hitch or blink on the first extended light, without delaying plain-light readiness.
            drawExt = extPasses.compile("draw_ext", FULL, drawVertex, drawFragment, true, LightShaders.EXT_DEFINE, 1, "uDepth");
            history = passes.compile("history", RATIO, screenVertex, scene + LightShaders.HISTORY, false, null, 0,
                "uDepth", "uFull", "uShown", "uPast");
            smoothNear = passes.compile("smooth_near", RATIO, screenVertex, scene + LightShaders.SMOOTH, false, "STEP", 1, "uDepth", "uRatio");
            smoothFar = passes.compile("smooth_far", RATIO, screenVertex, scene + LightShaders.SMOOTH, false, "STEP", 2, "uDepth", "uRatio");
            blend = passes.compile("blend", SCREEN, screenVertex, scene + LightShaders.BLEND, false, null, 0,
                "uDepth", "uColor", "uSurface", "uAir", "uCore", "uRatio");
            frameData = ring;
            blocks = blockTex;
        } catch (RuntimeException | Error e) {
            if (blockTex != null) {
                blockTex.close();
            }
            if (ring != null) {
                ring.close();
            }
            closePipelines(passes, extPasses);
            throw e;
        }
    }

    /** Releases the cached {@link ClientLevel} reference and shadow history on world change. */
    void clearLevel() {
        gridLevel = null;
        past = false;
    }

    /** Drops the shadows of the last frames. Call it for a frame without lights. */
    void skip() {
        past = false;
        if (width != 0 && ++idle > IDLE_FRAMES) {
            dropTargets();
        }
    }

    /**
     * Draws the first {@code count} lights onto {@code target}.
     *
     * @param camera where the world was drawn from
     * @param dx how far the camera that the lights are relative to is from {@code camera}
     * @param view the rotation from the world to the camera
     * @param projection the projection that the world was drawn with, bobbing included
     * @param focal un-bobbed vertical projection scale ({@code camera.projectionMatrix.m11()})
     */
    void draw(
        int count, RenderTarget target, ClientLevel level, Vec3 camera, float dx, float dy, float dz,
        Matrix4fc view, Matrix4fc projection, float focal, float seconds
    ) {
        if (count <= 0 || target == null || level == null || camera == null
            || target.width < 2 || target.height < 2
            || target.getColorTexture() == null || target.getColorTextureView() == null
            || target.getDepthTextureView() == null || !passes.ready()) {
            skip();
            return;
        }
        count = Math.min(count, MAX_LIGHTS);
        sanitizeJoinFlags(lightData, count);
        int batches = drawableBatches(lightData, count, extPasses);
        boolean hasFast = (batches & BATCH_FAST) != 0;
        boolean hasExt = (batches & BATCH_EXT) != 0;
        idle = 0;
        if (dx != 0.0f || dy != 0.0f || dz != 0.0f) {
            for (int at = 0; at < count * LIGHT_BYTES; at += LIGHT_BYTES) {
                lightData.putFloat(at, lightData.getFloat(at) + dx);
                lightData.putFloat(at + 4, lightData.getFloat(at + 4) + dy);
                lightData.putFloat(at + 8, lightData.getFloat(at + 8) + dz);
            }
        }
        fit(target.width, target.height);
        projection.mul(view, clip);
        syncBlocks(level, camera);
        CommandEncoder encoder = device.createCommandEncoder();
        if (gridChanged) {
            encoder.writeToTexture(blocks.texture, blockBits.clear(), 0, 0, 0, 0, GRID_WIDTH, GRID_HEIGHT);
            gridChanged = false;
        }
        GpuBufferSlice data = upload(count, camera, focal, seconds);
        encoder.copyTextureToTexture(target.getColorTexture(), picture.texture, 0, 0, 0, 0, 0, width, height);

        GpuTextureView depth = target.getDepthTextureView();
        try (RenderPass pass = encoder.createRenderPass(toTraced)) {
            bind(pass, trace, data, depth);
            bind(pass, "uBlocks", blocks);
            pass.draw(4, count, 0, 0);
        }
        try (RenderPass pass = encoder.createRenderPass(toFull)) {
            if (hasFast) {
                bind(pass, draw, data, depth);
                pass.draw(4, count, 0, 0);
            }
            if (hasExt) {
                bind(pass, drawExt, data, depth);
                pass.draw(4, count, 0, 0);
            }
        }
        try (RenderPass pass = encoder.createRenderPass(toRatio[turn])) {
            bind(pass, history, data, depth);
            bind(pass, "uFull", traced[0]);
            bind(pass, "uShown", traced[1]);
            pass.setUniform("uPast", ratio[1 - turn].view, Passes.sampler(FilterMode.LINEAR));
            pass.draw(3, 1, 0, 0);
        }
        smooth(encoder, smoothNear, data, depth, ratio[turn], 2);
        smooth(encoder, smoothFar, data, depth, ratio[2], 3);
        if (screen != target.getColorTextureView()) {
            screen = target.getColorTextureView();
            RenderPassDescriptor.Builder to = RenderPassDescriptor.builder(SCREEN);
            to.withAttachment(screen);
            toScreen = to.build();
        }
        try (RenderPass pass = encoder.createRenderPass(toScreen)) {
            bind(pass, blend, data, depth);
            bind(pass, "uColor", picture);
            bind(pass, "uSurface", full[0]);
            bind(pass, "uAir", full[1]);
            bind(pass, "uCore", full[2]);
            pass.setUniform("uRatio", ratio[3].view, Passes.sampler(FilterMode.LINEAR));
            pass.draw(3, 1, 0, 0);
        }
        frameData.rotate();
        turn = 1 - turn;
        past = true;
        frame++;
    }

    private void smooth(CommandEncoder encoder, Passes.Pass step, GpuBufferSlice data, GpuTextureView depth, Target from, int to) {
        try (RenderPass pass = encoder.createRenderPass(toRatio[to])) {
            bind(pass, step, data, depth);
            bind(pass, "uRatio", from);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static RenderPassDescriptor onto(RenderPassLayout layout, boolean clear, Target... targets) {
        RenderPassDescriptor.Builder to = RenderPassDescriptor.builder(layout);
        for (Target t : targets) {
            if (clear) {
                to.withAttachment(t.view, ZERO);
            } else {
                to.withAttachmentDontLoad(t.view);
            }
        }
        return to.build();
    }

    private static void bind(RenderPass pass, Passes.Pass step, GpuBufferSlice data, GpuTextureView depth) {
        pass.setPipeline(step.pipeline);
        pass.setUniform("LightUbo", data);
        pass.setUniform("uDepth", depth, Passes.sampler(FilterMode.NEAREST));
    }

    private static void bind(RenderPass pass, String name, Target from) {
        pass.setUniform(name, from.view, Passes.sampler(FilterMode.NEAREST));
    }

    private GpuBufferSlice upload(int count, Vec3 camera, float focal, float seconds) {
        Vec3 move = camera.subtract(lastCamera);
        past = past && move.lengthSqr() < MAX_MOVE * MAX_MOVE;
        float halfWidth = (width + 1) / 2;
        float halfHeight = (height + 1) / 2;
        try (GpuBufferSlice.MappedView mapped = frameData.currentBuffer().map(false, true)) {
            ByteBuffer out = mapped.data().order(ByteOrder.nativeOrder());
            clip.get(0, out);
            clip.invert(scratch).get(64, out);
            lastView.get(128, out);
            out.position(192);
            put(out, (float) (camera.x - gridAt[0] * 16.0), (float) (camera.y - gridAt[1] * 16.0),
                (float) (camera.z - gridAt[2] * 16.0), gridLevel != null ? 1.0f : 0.0f);
            put(out, (float) move.x, (float) move.y, (float) move.z, past ? 1.0f : 0.0f);
            put(out, width, height, 1.0f / width, 1.0f / height);
            put(out, halfWidth, halfHeight, 1.0f / halfWidth, 1.0f / halfHeight);
            float pxPerBlock = Math.abs(focal) * height * 0.5f;
            if (!Float.isFinite(pxPerBlock) || pxPerBlock < 1.0e-3f) {
                pxPerBlock = 1.0e-3f;
            }
            put(out, frame & 63, seconds, count, pxPerBlock);
            findLenses(count);
            put(out, lenses[0], lenses[1], lenses[2], lenses[3]);
            out.put(lights, 0, count * LIGHT_BYTES);
        }
        lastView.set(clip);
        lastCamera = camera;
        return frameData.currentBuffer().slice();
    }

    private void findLenses(int count) {
        Arrays.fill(lenses, -1.0f);
        int n = 0;
        for (int i = 0; i < count && n < MAX_LENSES; i++) {
            if (((int) lightData.getFloat((i + 1) * LIGHT_BYTES - 4) & 255) == LENS) {
                lenses[n++] = i;
            }
        }
    }

    /**
     * Defense-in-depth host pass over packed {@code QUERY_LIGHTS} records before upload.
     *
     * <p>Cross-mod {@link #FLAG_JOIN} isolation is enforced in {@code runtime.lights} (which tracks
     * owning mod slots). This pass additionally clears {@link #FLAG_JOIN} on index 0, on or
     * immediately after a {@link #LENS} or unknown shape, and clamps non-finite or out-of-range
     * {@code v5.w} tag words so shader indexing stays bounded.
     *
     * @return the number of distinct joined runs among non-lens lights in {@code 0..n}
     */
    static int sanitizeJoinFlags(ByteBuffer data, int count) {
        int n = Math.max(0, Math.min(count, Math.min(MAX_LIGHTS, data.capacity() / LIGHT_BYTES)));
        boolean prevJoinable = false;
        int runs = 0;
        for (int i = 0; i < n; i++) {
            int off = (i + 1) * LIGHT_BYTES - 4;
            float raw = data.getFloat(off);
            int base = i * LIGHT_BYTES;
            if (!Float.isFinite(raw) || raw < 0.0f || raw > PACKED_BITS_MASK || (((int) raw) & 0xFF) > LENS) {
                // Make corrupt records inert without consuming one of the four lens slots.
                data.putFloat(base + 12, 0.0f); // width
                data.putFloat(base + 28, 0.0f); // reach
                data.putFloat(base + 76, 0.0f); // power
                data.putFloat(base + 80, 0.0f); // glow
                data.putFloat(off, 0.0f);
                prevJoinable = false;
                continue;
            }
            int bits = (int) raw;
            int kind = bits & 0xFF;
            boolean joinable = kind < LENS;
            int clean = bits;
            if ((!joinable || !prevJoinable) && (clean & FLAG_JOIN) != 0) {
                clean &= ~FLAG_JOIN;
            }
            if (clean != bits || raw != (float) bits) {
                data.putFloat(off, clean);
            }
            if (joinable && (clean & FLAG_JOIN) == 0) {
                runs++;
            }
            prevJoinable = joinable;
        }
        return runs;
    }

    /** Returns {@code true} when a packed {@code shape | flags} tag sets any extended option bit. */
    static boolean usesExtendedOptions(int bits) {
        return (bits & EXT_MASK) != 0;
    }

    /**
     * Classifies the first {@code count} packed lights into {@link #BATCH_FAST} and/or
     * {@link #BATCH_EXT} for the {@code draw} render pass.
     *
     * <p>Matches the vertex-shader filter in {@link LightShaders#LIGHT_VERTEX}: lenses and
     * invalid tags are ignored, and a plain light immediately before a non-lens {@link #FLAG_JOIN}
     * light is routed to {@link #BATCH_EXT} so its end rounds and the whole joined run stays in
     * one variant.
     */
    static int classifyDrawBatches(ByteBuffer data, int count) {
        int n = Math.max(0, Math.min(count, Math.min(MAX_LIGHTS, data.capacity() / LIGHT_BYTES)));
        int mask = 0;
        for (int i = 0; i < n && mask != (BATCH_FAST | BATCH_EXT); i++) {
            mask |= batchOf(data, i, n);
        }
        return mask;
    }

    /** The batch of light {@code i} of {@code n}, or 0 for a lens or an invalid tag. */
    private static int batchOf(ByteBuffer data, int i, int n) {
        int bits = readValidTag(data, i);
        if (bits < 0 || (bits & 0xFF) >= LENS) {
            return 0;
        }
        boolean ext = (bits & EXT_MASK) != 0;
        if (!ext && i + 1 < n) {
            int next = readValidTag(data, i + 1);
            ext = next >= 0 && (next & 0xFF) < LENS && (next & FLAG_JOIN) != 0;
        }
        return ext ? BATCH_EXT : BATCH_FAST;
    }

    /**
     * The batches to draw this frame. While {@code extended} still compiles, or if it never does, the
     * lights of {@link #BATCH_EXT} are left out and the others go on. The start of a joined run waits
     * with the run, so that it does not change its shape later.
     */
    static int drawableBatches(ByteBuffer data, int count, Passes extended) {
        int batches = classifyDrawBatches(data, count);
        if ((batches & BATCH_EXT) == 0 || extended.readyIfItCompiles()) {
            return batches;
        }
        int n = Math.max(0, Math.min(count, Math.min(MAX_LIGHTS, data.capacity() / LIGHT_BYTES)));
        for (int i = 0; i < n; i++) {
            if (batchOf(data, i, n) == BATCH_EXT) {
                // Shadows are traced for all lights with power, so without this it would thin out those of the others.
                data.putFloat(i * LIGHT_BYTES + 76, 0.0f);
            }
        }
        return batches & ~BATCH_EXT;
    }

    /** Returns {@code true} when any non-lens light in {@code 0..count} needs {@code draw_ext}. */
    static boolean needsExtendedShader(ByteBuffer data, int count) {
        return (classifyDrawBatches(data, count) & BATCH_EXT) != 0;
    }

    private static int readValidTag(ByteBuffer data, int index) {
        float raw = data.getFloat((index + 1) * LIGHT_BYTES - 4);
        if (!Float.isFinite(raw) || raw < 0.0f || raw > PACKED_BITS_MASK) {
            return -1;
        }
        return (int) raw;
    }

    /** Closes both the extended and base pipeline groups, even if the first throws. */
    static void closePipelines(Passes base, Passes extended) {
        try {
            if (extended != null) {
                extended.close();
            }
        } finally {
            if (base != null) {
                base.close();
            }
        }
    }

    private static void put(ByteBuffer out, float x, float y, float z, float w) {
        out.putFloat(x).putFloat(y).putFloat(z).putFloat(w);
    }

    // -----------------------------------------------------------------------
    // Blocks that stop light
    // -----------------------------------------------------------------------

    /** Keeps the grid of 4 x 4 x 4 sections around the camera up to date. */
    private void syncBlocks(ClientLevel level, Vec3 camera) {
        // The camera stays in the middle half, so the grid moves only every 16 blocks.
        int x = Mth.floor(camera.x / 16.0 + 0.5) - GRID / 2;
        int y = Mth.floor(camera.y / 16.0 + 0.5) - GRID / 2;
        int z = Mth.floor(camera.z / 16.0 + 0.5) - GRID / 2;
        int todo = GRID_REFRESH;
        if (level != gridLevel || x != gridAt[0] || y != gridAt[1] || z != gridAt[2]) {
            past = past && level == gridLevel;
            gridLevel = level;
            gridAt[0] = x;
            gridAt[1] = y;
            gridAt[2] = z;
            todo = GRID_SECTIONS;
        }
        for (int i = 0; i < todo; i++) {
            int at = gridNext;
            gridNext = (gridNext + 1) % GRID_SECTIONS;
            readSection(level, at & 3, at >> 4, (at >> 2) & 3);
        }
    }

    private void readSection(ClientLevel level, int gx, int gy, int gz) {
        LevelChunkSection section = null;
        int index = level.getSectionIndexFromSectionY(gridAt[1] + gy);
        LevelChunk chunk = level.getChunkSource().getChunk(gridAt[0] + gx, gridAt[2] + gz, ChunkStatus.FULL, false);
        if (chunk != null && index >= 0 && index < chunk.getSections().length) {
            section = chunk.getSections()[index];
            if (section.hasOnlyAir()) {
                section = null;
            }
        }
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                int row = 0;
                if (section != null) {
                    for (int x = 0; x < 16; x++) {
                        if (stopsLight(section.getBlockState(x, y, z))) {
                            row |= 1 << x;
                        }
                    }
                }
                int at = gridByte(gx, gy, gz, y, z);
                if (blockBits.get(at) != (byte) row || blockBits.get(at + 1) != (byte) (row >> 8)) {
                    blockBits.put(at, (byte) row).put(at + 1, (byte) (row >> 8));
                    gridChanged = true;
                }
            }
        }
    }

    /** Where a row of 16 blocks starts: bit {@code y << 12 | z << 6 | x}, as the shader reads it. */
    static int gridByte(int gx, int gy, int gz, int y, int z) {
        return ((gy * 16 + y) << 12 | (gz * 16 + z) << 6 | gx * 16) >> 3;
    }

    private static boolean stopsLight(BlockState state) {
        return state.isSolidRender() || state.getBlock() instanceof LeavesBlock;
    }

    // -----------------------------------------------------------------------
    // Pipelines and targets
    // -----------------------------------------------------------------------

    private void fit(int w, int h) {
        if (w == width && h == height) {
            return;
        }
        dropTargets();
        width = w;
        height = h;
        int hw = (w + 1) / 2;
        int hh = (h + 1) / 2;
        picture = new Target("light picture", GpuFormat.RGBA8_UNORM, w, h);
        for (int i = 0; i < full.length; i++) {
            full[i] = new Target("light full " + i, HDR, w, h);
        }
        for (int i = 0; i < traced.length; i++) {
            traced[i] = new Target("light traced " + i, HDR, hw, hh);
        }
        for (int i = 0; i < ratio.length; i++) {
            ratio[i] = new Target("light shadow " + i, HDR, hw, hh);
            toRatio[i] = onto(RATIO, false, ratio[i]);
        }
        toFull = onto(FULL, true, full);
        toTraced = onto(TRACE, true, traced);
    }

    private void dropTargets() {
        if (picture != null) {
            picture.close();
            picture = null;
        }
        for (Target[] group : List.of(full, traced, ratio)) {
            for (int i = 0; i < group.length; i++) {
                if (group[i] != null) {
                    group[i].close();
                    group[i] = null;
                }
            }
        }
        toFull = null;
        toTraced = null;
        toScreen = null;
        screen = null;
        Arrays.fill(toRatio, null);
        width = 0;
        height = 0;
        gridLevel = null;
        past = false;
    }

    @Override
    public void close() {
        dropTargets();
        blocks.close();
        frameData.close();
        closePipelines(passes, extPasses);
    }
}
