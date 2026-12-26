package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldRenderCodec;
import com.marrow.hostcore.WorldRenderCodec.PlayerArm;
import com.marrow.hostcore.WorldRenderCodec.UiEntity;
import com.marrow.hostcore.WorldRenderCodec.WorldItem;
import com.marrow.hostcore.WorldRenderCodec.WorldText;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.LongFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.pip.GuiEntityRenderer;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-only renderer for {@code Gpu.world_item_draw} (in-world and first-person held-item
 * sub-items), {@code Gpu.world_text_draw} (crisp Minecraft-font 3D text), and {@code Ui.entity}
 * (3D entity model preview in HUD/GUI) on standalone vanilla Minecraft {@code 26.4.1}.
 *
 * <p>Uses Renderpearl / {@link FeatureRenderDispatcher} and {@link GuiGraphicsExtractor#entity}
 * exclusively (zero OpenGL paths). All queues are strictly bounded per frame and cleared at
 * {@link #endFrame()}, level change, disconnect, and shutdown.
 */
public final class Mc264WorldItemText implements AutoCloseable {
    /** Resolves {@code (itemHash, metaId)} into a display {@link ItemStack} (never throws). */
    @FunctionalInterface
    public interface StackResolver {
        ItemStack resolve(long itemHash, int metaId);
    }

    private record StackKey(long itemHash, int metaId) {}

    private static final int STACK_CACHE_MAX = 1024;
    private static final int PREVIEW_ENTITY_CACHE_MAX = 32;
    private static final int MAX_PIP_GUI_DIM = 512;
    private static final double DEPTH_BIAS_BLOCKS = 0.002;

    private final StackResolver stackResolver;
    private final LongFunction<Entity> liveEntityResolver;

    private final ArrayList<WorldItem> worldItems = new ArrayList<>();
    private final ArrayList<WorldItem> mainHandItems = new ArrayList<>();
    private final ArrayList<WorldItem> offHandItems = new ArrayList<>();
    private final ArrayList<WorldItem> cameraItems = new ArrayList<>();
    private final ArrayList<PlayerArm> playerArms = new ArrayList<>();
    private final ArrayList<WorldText> worldTexts = new ArrayList<>();
    private final ArrayList<UiEntity> uiEntities = new ArrayList<>();

    private record WorldEntityCmd(
        int slot, long typeHash, double x, double y, double z,
        float yawDeg, float pitchDeg, float scale, int flags
    ) {}
    private static final float SPAWNER_BASE_SCALE = 0.53125f;
    private static final ArrayList<WorldEntityCmd> PENDING_WORLD_ENTITIES = new ArrayList<>();

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_WORLD_ENTITY_DRAW}. */
    static int syncWorldEntityDraw(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 4) return -1;
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        return syncWorldEntityDrawUncheckedThread(in, inLen, out, outCap);
    }

    /** Thread-check-free {@code SYNC_OP_WORLD_ENTITY_DRAW} handler shared with unit tests. */
    static int syncWorldEntityDrawUncheckedThread(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8 || out == null || outCap < 4) return -1;
        int slot = com.marrow.hostcore.HostCallCodec.getLe32(in, 0);
        int count = com.marrow.hostcore.HostCallCodec.getLe32(in, 4);
        int stride = com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_INSTANCE_BYTES;
        int maxPerFrame = com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_MAX_PER_FRAME;
        if (count < 0 || count > maxPerFrame || inLen != 8 + count * stride) return -1;
        int accepted = 0;
        synchronized (PENDING_WORLD_ENTITIES) {
            for (int i = 0; i < count && PENDING_WORLD_ENTITIES.size() < maxPerFrame; i++) {
                int at = 8 + i * stride;
                long typeHash = com.marrow.hostcore.HostCallCodec.getLe64(in, at);
                double x = Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(in, at + 8));
                double y = Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(in, at + 16));
                double z = Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(in, at + 24));
                float yaw = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, at + 32));
                float pitch = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, at + 36));
                float scale = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, at + 40));
                int flags = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 44);
                if (typeHash == 0L
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(yaw) || !Float.isFinite(pitch)
                    || !Float.isFinite(scale) || scale <= 0.0f
                    || scale > com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_MAX_SCALE
                    || (flags & ~com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_FLAGS_MASK) != 0) {
                    continue;
                }
                PENDING_WORLD_ENTITIES.add(new WorldEntityCmd(slot, typeHash, x, y, z, yaw, pitch, scale, flags));
                accepted++;
            }
        }
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, accepted);
        return 4;
    }

    /** Removes queued in-world entity draws submitted by {@code slot}. */
    static void clearWorldEntitiesBySlot(int slot) {
        synchronized (PENDING_WORLD_ENTITIES) {
            PENDING_WORLD_ENTITIES.removeIf(c -> c.slot() == slot);
        }
    }

    /** Clears all queued in-world entity draws (used by frame end, reset, and unit tests). */
    static void clearPendingWorldEntities() {
        synchronized (PENDING_WORLD_ENTITIES) {
            PENDING_WORLD_ENTITIES.clear();
        }
    }

    static int pendingWorldEntityCount() {
        synchronized (PENDING_WORLD_ENTITIES) {
            return PENDING_WORLD_ENTITIES.size();
        }
    }

    // Reusable render-thread buffers (no per-frame SubmitNodeStorage/PoseStack churn).
    private SubmitNodeStorage levelNodes;
    private SubmitNodeStorage flatNodes;
    private SubmitNodeStorage gui3dNodes;
    private final ArrayList<ItemStackRenderState> itemStatePool = new ArrayList<>();
    private int itemStateCursor;
    private final ArrayList<BlockModelRenderState> blockStatePool = new ArrayList<>();
    private int blockStateCursor;
    private BlockModelResolver blockModelResolver;
    private ModelManager boundModelManager;
    private final HashMap<Long, Block> blockByHash = new HashMap<>();
    private int indexedBlockCount = -1;
    private PoseStack poseStack;
    private final Quaternionf quatScratch = new Quaternionf();
    private final Matrix4f invViewRotScratch = new Matrix4f();
    private BlockPos.MutableBlockPos posScratch;
    private ProjectionMatrixBuffer worldProjBuf;

    // Dedicated GuiRenderer for Ui.entity and Ui.block_scene between base and elevated ui48 layers.
    private GuiRenderState entityGuiState;
    private GuiRenderer entityGuiRenderer;
    private FeatureRenderDispatcher boundFrd;
    private EntityRenderDispatcher boundErd;

    private final Map<StackKey, ItemStack> stackCache = new LinkedHashMap<>(128, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override
        protected boolean removeEldestEntry(Map.Entry<StackKey, ItemStack> eldest) {
            return size() > STACK_CACHE_MAX;
        }
    };
    private final Map<Long, Entity> previewEntities = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Entity> eldest) {
            return size() > PREVIEW_ENTITY_CACHE_MAX;
        }
    };
    private ClientLevel previewEntityLevel;
    private final HashMap<Long, EntityType<?>> entityTypeByHash = new HashMap<>();
    private int indexedEntityTypeCount = -1;
    private boolean warnedWorldFail;
    private boolean warnedEntityFail;
    private boolean warnedEntityPhaseLate;

    public Mc264WorldItemText(StackResolver stackResolver, LongFunction<Entity> liveEntityResolver) {
        this.stackResolver = stackResolver;
        this.liveEntityResolver = liveEntityResolver;
    }

    /** Returns {@code true} when at least one {@code Ui.entity} preview is queued for post-GUI flush. */
    public boolean hasPendingUiEntities() {
        return !uiEntities.isEmpty() || Mc264BlockScene.hasPendingUiScenes();
    }

    /** Returns the queued world-space item count (for tests). */
    public int pendingWorldItemCount() {
        return worldItems.size();
    }

    /** Returns the queued first-person hand and camera-space item count (for tests). */
    public int pendingHandItemCount() {
        return mainHandItems.size() + offHandItems.size() + cameraItems.size();
    }

    /** Returns the queued {@code WORLD_ITEM_SPACE_CAMERA} item count (for tests). */
    public int pendingCameraItemCount() {
        return cameraItems.size();
    }

    /** Returns the queued {@code Gpu.player_arm_draw} count (for tests). */
    public int pendingPlayerArmCount() {
        return playerArms.size();
    }

    /** Returns the queued world-space text count (for tests). */
    public int pendingWorldTextCount() {
        return worldTexts.size();
    }

    /** Returns the queued world-space text command at {@code index} (for tests). */
    WorldText pendingWorldText(int index) {
        return worldTexts.get(index);
    }

    /** Returns the queued {@code Ui.entity} count (for tests). */
    public int pendingUiEntityCount() {
        return uiEntities.size();
    }

    /**
     * Decodes a {@code CMD_MRHI_RESOURCE} packet ({@code 26..28}) immediately on the render thread
     * so shared MRHI arena slices can be marked consumed right away.
     */
    public boolean applyResourcePacket(ByteBuffer bb) {
        if (bb == null || bb.remaining() < WorldRenderCodec.HEADER_BYTES) {
            return false;
        }
        int sub = bb.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(bb.position());
        if (sub == WorldRenderCodec.MRHI_RES_WORLD_ITEMS) {
            return WorldRenderCodec.decodeWorldItems(bb, worldItems, mainHandItems, offHandItems, cameraItems) >= 0;
        }
        if (sub == WorldRenderCodec.MRHI_RES_WORLD_TEXT) {
            return WorldRenderCodec.decodeWorldTexts(bb, worldTexts) >= 0;
        }
        if (sub == WorldRenderCodec.MRHI_RES_UI_ENTITY) {
            UiEntity cmd = WorldRenderCodec.decodeUiEntity(bb);
            if (cmd == null) return false;
            if (uiEntities.size() < WorldRenderCodec.MAX_UI_ENTITIES_PER_FRAME) {
                uiEntities.add(cmd);
            }
            return true;
        }
        if (sub == WorldRenderCodec.MRHI_RES_PLAYER_ARM) {
            PlayerArm cmd = WorldRenderCodec.decodePlayerArm(bb);
            if (cmd == null) return false;
            if (playerArms.size() < WorldRenderCodec.MAX_PLAYER_ARMS_PER_FRAME) {
                playerArms.add(cmd);
            }
            return true;
        }
        return false;
    }

    /** Maps a validated SDK {@code ITEM_DISPLAY_*} code to {@link ItemDisplayContext}. */
    static ItemDisplayContext mapDisplayContext(int code) {
        return switch (code) {
            case 0 -> ItemDisplayContext.NONE;
            case 1 -> ItemDisplayContext.THIRD_PERSON_LEFT_HAND;
            case 2 -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            case 3 -> ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
            case 4 -> ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
            case 5 -> ItemDisplayContext.HEAD;
            case 6 -> ItemDisplayContext.GUI;
            case 7 -> ItemDisplayContext.GROUND;
            case 8 -> ItemDisplayContext.FIXED;
            case 9 -> ItemDisplayContext.ON_SHELF;
            default -> ItemDisplayContext.FIXED;
        };
    }

    /** Computes auto-fit or explicit GUI-pixels-per-block scale for {@code Ui.entity}. */
    public static float computeEntityScale(float requested, int boxW, int boxH, float bbWidth, float bbHeight) {
        if (requested > 0.0f && Float.isFinite(requested)) {
            return Math.min(requested, WorldRenderCodec.MAX_UI_ENTITY_SCALE);
        }
        float extent = Math.max(0.5f, Math.max(
            Float.isFinite(bbWidth) ? bbWidth : 0.6f,
            Float.isFinite(bbHeight) ? bbHeight : 1.8f));
        float box = Math.max(1, Math.min(boxW, boxH));
        return Math.max(1.0f, Math.min(WorldRenderCodec.MAX_UI_ENTITY_SCALE, (box * 0.62f) / extent));
    }

    /** Computes packed Minecraft light coords for an item or text command. */
    static int resolvePackedLight(
        ClientLevel level, BlockPos.MutableBlockPos scratch,
        double x, double y, double z,
        int blockLight, int skyLight,
        boolean fullbright, boolean autoLight, boolean minLight
    ) {
        if (fullbright) {
            return LightCoordsUtil.FULL_BRIGHT;
        }
        int bl = Math.max(0, Math.min(15, blockLight));
        int sl = Math.max(0, Math.min(15, skyLight));
        if (autoLight && level != null) {
            scratch.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
            int sb = level.getBrightness(LightLayer.BLOCK, scratch);
            int ss = level.getBrightness(LightLayer.SKY, scratch);
            if (minLight) {
                bl = Math.max(bl, sb);
                sl = Math.max(sl, ss);
            } else {
                bl = sb;
                sl = ss;
            }
        }
        return LightCoordsUtil.pack(bl, sl);
    }

    /** Computes horizontal text X offset in font pixels for {@code WORLD_TEXT_ALIGN_*}. */
    public static float computeAlignedTextX(int flags, int textWidthPx) {
        int align = flags & WorldRenderCodec.TEXT_ALIGN_MASK;
        if (align == WorldRenderCodec.TEXT_ALIGN_CENTER) {
            return -textWidthPx * 0.5f;
        }
        if (align == WorldRenderCodec.TEXT_ALIGN_RIGHT) {
            return -textWidthPx;
        }
        return 0.0f;
    }

    /** Prepares an extracted {@link EntityRenderState} for clean GUI portrait rendering. */
    public static void prepareGuiEntityState(EntityRenderState state) {
        if (state == null) return;
        state.shadowPieces.clear();
        state.shadowRadius = 0.0f;
        state.outlineColor = 0;
        state.nameTag = null;
        state.scoreText = null;
        state.leashStates = null;
        if (state instanceof BoatRenderState boat) {
            // Required in 26.4.1 to avoid the OIT water-mask crash inside GUI PiP passes.
            boat.isUnderWater = true;
            boat.yRot = 0.0f;
        }
        if (state instanceof LivingEntityRenderState living) {
            float sc = living.scale;
            if (Float.isFinite(sc) && sc > 1.0e-4f && sc != 1.0f) {
                living.boundingBoxWidth /= sc;
                living.boundingBoxHeight /= sc;
                living.eyeHeight /= sc;
            }
            living.scale = 1.0f;
            living.bodyRot = 180.0f;
            living.yRot = 0.0f;
            living.xRot = 0.0f;
        }
    }

    private ItemStackRenderState nextItemState() {
        if (itemStateCursor < itemStatePool.size()) {
            ItemStackRenderState st = itemStatePool.get(itemStateCursor++);
            st.clear();
            return st;
        }
        ItemStackRenderState st = new ItemStackRenderState();
        itemStatePool.add(st);
        itemStateCursor++;
        return st;
    }

    private BlockModelRenderState nextBlockState() {
        if (blockStateCursor < blockStatePool.size()) {
            BlockModelRenderState st = blockStatePool.get(blockStateCursor++);
            st.clear();
            return st;
        }
        BlockModelRenderState st = new BlockModelRenderState();
        blockStatePool.add(st);
        blockStateCursor++;
        return st;
    }

    private BlockModelResolver resolveBlockModelResolver(Minecraft mc) {
        ModelManager mm = mc.getModelManager();
        if (mm == null) return null;
        if (blockModelResolver == null || boundModelManager != mm) {
            blockModelResolver = new BlockModelResolver(mm);
            boundModelManager = mm;
        }
        return blockModelResolver;
    }

    BlockState resolveBlockState(long blockHash, int stateId) {
        if (stateId != 0) {
            if (stateId < 0) return null;
            BlockState st = Block.stateById(stateId);
            return (st == null || st.isAir()) ? null : st;
        }
        if (blockHash == 0L) return null;
        int sz = BuiltInRegistries.BLOCK.size();
        if (indexedBlockCount != sz) {
            blockByHash.clear();
            for (Block b : BuiltInRegistries.BLOCK) {
                Identifier key = BuiltInRegistries.BLOCK.getKey(b);
                if (key != null) {
                    blockByHash.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), b);
                }
            }
            indexedBlockCount = sz;
        }
        Block b = blockByHash.get(Long.valueOf(blockHash));
        if (b == null) return null;
        BlockState st = b.defaultBlockState();
        return st.isAir() ? null : st;
    }

    private ItemStack lookupStack(long itemHash, int metaId) {
        if (stackResolver == null || itemHash == 0L) return ItemStack.EMPTY;
        StackKey key = new StackKey(itemHash, metaId);
        ItemStack cached = stackCache.get(key);
        if (cached != null) return cached;
        ItemStack resolved = stackResolver.resolve(itemHash, metaId);
        if (resolved == null || resolved.isEmpty()) {
            // Do not negatively cache non-zero metaId in case its MCP1 delta arrives next tick.
            if (metaId == 0) {
                stackCache.put(key, ItemStack.EMPTY);
            }
            return ItemStack.EMPTY;
        }
        stackCache.put(key, resolved);
        return resolved;
    }

    private void ensureNodes() {
        if (levelNodes == null) {
            levelNodes = new SubmitNodeStorage();
            flatNodes = new SubmitNodeStorage();
            gui3dNodes = new SubmitNodeStorage();
            poseStack = new PoseStack();
            posScratch = new BlockPos.MutableBlockPos();
        }
    }

    /**
     * Submits the {@link WorldRenderCodec#ITEM_FLAG_ENTITY_PHASE} items queued before this frame's world
     * ({@code on_frame_begin}) next to the entities of the level, and leaves the others for {@link #flushWorldPost}.
     * The model-view stack already holds the camera rotation here, as it does for entities.
     */
    void submitEntityPhaseItems(
        Minecraft mc, HostCoreRuntime runtime, CameraRenderState camera, SubmitNodeCollector collector
    ) {
        if (worldItems.isEmpty() || mc == null || mc.level == null || camera == null || camera.pos == null) {
            return;
        }
        ItemModelResolver imr = mc.getItemModelResolver();
        if (imr == null) return;
        ensureNodes();
        int kept = 0;
        try {
            for (int i = 0, n = worldItems.size(); i < n; i++) {
                WorldItem wi = worldItems.get(i);
                if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE) == 0) {
                    worldItems.set(kept++, wi);
                } else {
                    submitWorldItem(wi, mc, imr, mc.level, camera, collector);
                }
            }
        } catch (RuntimeException ex) {
            warnWorldFail(runtime, ex);
        }
        worldItems.subList(kept, worldItems.size()).clear();
    }

    /** Which lighting an item was submitted for, or {@code NONE} when it has nothing to draw. */
    private enum Lit { NONE, LEVEL, FLAT, GUI_3D }

    /** Submits one world-space item to {@code levelTarget}, or to {@link #flatNodes} / {@link #gui3dNodes} when flat lit. */
    private Lit submitWorldItem(
        WorldItem wi, Minecraft mc, ItemModelResolver imr, ClientLevel level,
        CameraRenderState camera, SubmitNodeCollector levelTarget
    ) {
        return submitItem(wi, mc, imr, level, camera, levelTarget, false, null);
    }

    /** Submits one world-space or camera-space item to {@code levelTarget}, or to flat-lit node storages. */
    private Lit submitItem(
        WorldItem wi, Minecraft mc, ItemModelResolver imr, ClientLevel level,
        CameraRenderState camera, SubmitNodeCollector levelTarget,
        boolean cameraSpace, Matrix4f invViewRot
    ) {
        Vec3 camPos = camera.pos;
        boolean isBlock = (wi.flags() & WorldRenderCodec.ITEM_FLAG_BLOCK_STATE) != 0;
        ItemStackRenderState state = null;
        BlockModelRenderState blockState = null;
        if (isBlock) {
            BlockModelResolver bmr = resolveBlockModelResolver(mc);
            BlockState bs = bmr != null ? resolveBlockState(wi.itemHash(), wi.metaId()) : null;
            if (bs == null) return Lit.NONE;
            blockState = nextBlockState();
            bmr.update(blockState, bs, DisplayRenderer.BLOCK_DISPLAY_CONTEXT);
            if (blockState.isEmpty()) return Lit.NONE;
        } else {
            ItemStack stack = lookupStack(wi.itemHash(), wi.metaId());
            if (stack.isEmpty()) return Lit.NONE;
            state = nextItemState();
            int seed = (int) (wi.itemHash() ^ (wi.itemHash() >>> 32)) ^ wi.metaId();
            imr.updateForTopItem(
                state, stack, mapDisplayContext(wi.displayCtx()), level,
                cameraSpace ? mc.player : null, seed);
            if (state.isEmpty()) return Lit.NONE;
        }

        double dx = cameraSpace ? wi.x() : wi.x() - camPos.x;
        double dy = cameraSpace ? wi.y() : wi.y() - camPos.y;
        double dz = cameraSpace ? wi.z() : wi.z() - camPos.z;
        if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_DEPTH_BIAS) != 0) {
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > 0.05) {
                double pull = 1.0 - Math.min(0.05, DEPTH_BIAS_BLOCKS / dist);
                dx *= pull;
                dy *= pull;
                dz *= pull;
            }
        }
        double lx = cameraSpace ? camPos.x : wi.x();
        double ly = cameraSpace ? camPos.y : wi.y();
        double lz = cameraSpace ? camPos.z : wi.z();
        int light = resolvePackedLight(
            level, posScratch, lx, ly, lz,
            wi.blockLight(), wi.skyLight(),
            (wi.flags() & WorldRenderCodec.ITEM_FLAG_FULLBRIGHT) != 0,
            (wi.flags() & WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT) != 0,
            (wi.flags() & WorldRenderCodec.ITEM_FLAG_MIN_LIGHT) != 0);

        Lit lit = Lit.LEVEL;
        if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT) != 0) {
            lit = isBlock || state.usesBlockLight() ? Lit.GUI_3D : Lit.FLAT;
        }
        SubmitNodeCollector target = switch (lit) {
            case FLAT -> flatNodes;
            case GUI_3D -> gui3dNodes;
            default -> levelTarget;
        };

        quatScratch.set(wi.qx(), wi.qy(), wi.qz(), wi.qw()).normalize();
        boolean viewSpaceLight = lit != Lit.LEVEL;
        poseStack.pushPose();
        try {
            if (cameraSpace) {
                // Match GameRenderer.renderItemInHand: cancel ModelView's viewRotationMatrix for
                // camera-local placement while keeping normals world-oriented for LEVEL lighting.
                // Flat-lit items run with identity ModelView, so they stay directly in camera space.
                if (!viewSpaceLight && invViewRot != null) {
                    poseStack.mulPose(invViewRot);
                }
            } else if (viewSpaceLight && camera.viewRotationMatrix != null) {
                // Bake viewRotationMatrix into poseStack for flat-lit items (with identity ModelView)
                // so ITEMS_FLAT/LEVEL light normals uniformly on all 4 cardinal block facings.
                poseStack.mulPose(camera.viewRotationMatrix);
            }
            poseStack.translate(dx, dy, dz);
            poseStack.rotate(quatScratch);
            poseStack.scale(wi.sx(), wi.sy(), wi.sz());
            if (isBlock) {
                if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_BLOCK_CORNER_ORIGIN) == 0) {
                    poseStack.translate(-0.5f, -0.5f, -0.5f);
                }
                blockState.submit(poseStack, target, light, OverlayTexture.NO_OVERLAY, 0);
            } else {
                state.submit(poseStack, target, light, OverlayTexture.NO_OVERLAY, 0);
            }
        } finally {
            poseStack.popPose();
        }
        return lit;
    }

    private void warnWorldFail(HostCoreRuntime runtime, RuntimeException ex) {
        if (!warnedWorldFail && runtime != null) {
            warnedWorldFail = true;
            runtime.diagnostics().warn(
                "WORLD_ITEM_TEXT_FAIL",
                "Failed rendering world items/text: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    /**
     * Renders queued world-space 3D {@link ItemStack}s and 3D Minecraft-font text into
     * {@code mainRenderTarget} right after {@code LevelRenderer.render} (before {@code render3dHud}
     * clears the world depth buffer).
     */
    public void flushWorldPost(
        Minecraft mc, HostCoreRuntime runtime, CameraRenderState camera, Matrix4f projection
    ) {
        Mc264BlockScene.drainPendingClose();
        boolean hasBlockScenes = Mc264BlockScene.hasPendingWorldDraws();
        boolean hasWorldEntities;
        synchronized (PENDING_WORLD_ENTITIES) {
            hasWorldEntities = !PENDING_WORLD_ENTITIES.isEmpty();
        }
        if (worldItems.isEmpty() && worldTexts.isEmpty() && !hasBlockScenes && !hasWorldEntities) {
            return;
        }
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null
                || camera == null || camera.pos == null || projection == null) {
                return;
            }
            GpuDevice device = RenderSystem.tryGetDevice();
            RenderTarget rt = mc.gameRenderer.mainRenderTarget();
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            ItemModelResolver imr = mc.getItemModelResolver();
            if (device == null || rt == null || frd == null || imr == null) return;
            GpuTextureView color = rt.getColorTextureView();
            GpuTextureView depth = rt.getDepthTextureView();
            if (color == null || depth == null) return;

            ClientLevel level = mc.level;
            Vec3 camPos = camera.pos;
            ensureNodes();
            levelNodes.setUseImprovedTransparency(false);
            flatNodes.setUseImprovedTransparency(false);
            gui3dNodes.setUseImprovedTransparency(false);
            itemStateCursor = 0;
            blockStateCursor = 0;

            int levelCount = 0;
            int flatCount = 0;
            int gui3dCount = 0;

            for (int i = 0, n = worldItems.size(); i < n; i++) {
                WorldItem wi = worldItems.get(i);
                if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE) != 0 && !warnedEntityPhaseLate && runtime != null) {
                    warnedEntityPhaseLate = true;
                    runtime.diagnostics().warn(
                        "WORLD_ITEM_ENTITY_PHASE_LATE",
                        "WORLD_ITEM_FLAG_ENTITY_PHASE items came after the world was drawn, so water and stained glass hide them: "
                            + "queue them from on_frame_begin");
                }
                switch (submitWorldItem(wi, mc, imr, level, camera, levelNodes)) {
                    case LEVEL -> levelCount++;
                    case FLAT -> flatCount++;
                    case GUI_3D -> gui3dCount++;
                    case NONE -> { }
                }
            }

            Font font = mc.font;
            if (font != null && !worldTexts.isEmpty()) {
                for (int i = 0, n = worldTexts.size(); i < n; i++) {
                    WorldText wt = worldTexts.get(i);
                    FormattedCharSequence seq = Component.literal(wt.text()).getVisualOrderText();
                    int tw = font.width(seq);
                    float tx = computeAlignedTextX(wt.flags(), tw);
                    float ty = (wt.flags() & WorldRenderCodec.TEXT_FLAG_VCENTER) != 0
                        ? -font.lineHeight * 0.5f : 0.0f;
                    Font.DisplayMode mode;
                    if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_SEE_THROUGH) != 0) {
                        mode = Font.DisplayMode.SEE_THROUGH;
                    } else if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_POLYGON_OFFSET) != 0) {
                        mode = Font.DisplayMode.POLYGON_OFFSET;
                    } else {
                        mode = Font.DisplayMode.NORMAL;
                    }
                    boolean shadow = (wt.flags() & WorldRenderCodec.TEXT_FLAG_SHADOW) != 0;
                    int light = resolvePackedLight(
                        level, posScratch, wt.x(), wt.y(), wt.z(),
                        wt.blockLight(), wt.skyLight(),
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_FULLBRIGHT) != 0,
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_AUTO_LIGHT) != 0,
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_MIN_LIGHT) != 0);

                    if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_BILLBOARD) != 0 && camera.orientation != null) {
                        quatScratch.set(camera.orientation);
                    } else {
                        quatScratch.set(wt.qx(), wt.qy(), wt.qz(), wt.qw()).normalize();
                    }
                    poseStack.pushPose();
                    try {
                        poseStack.translate(wt.x() - camPos.x, wt.y() - camPos.y, wt.z() - camPos.z);
                        poseStack.rotate(quatScratch);
                        // Minecraft Font draws with +Y down; flip Y so identity quat faces +Z with +Y up.
                        poseStack.scale(wt.scale(), -wt.scale(), wt.scale());
                        levelNodes.order(1).submitText(
                            poseStack, tx, ty, seq, shadow, mode, light, wt.argb(), wt.bgArgb(), wt.outlineArgb());
                        levelCount++;
                    } finally {
                        poseStack.popPose();
                    }
                }
            }

            if (hasWorldEntities) {
                EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
                WorldEntityCmd[] batch;
                synchronized (PENDING_WORLD_ENTITIES) {
                    batch = PENDING_WORLD_ENTITIES.toArray(new WorldEntityCmd[0]);
                    PENDING_WORLD_ENTITIES.clear();
                }
                if (erd != null) {
                    for (WorldEntityCmd cmd : batch) {
                        try {
                            Entity ent = resolvePreviewEntity(level, 0L, cmd.typeHash());
                            if (ent == null) continue;
                            boolean spawnerFit = (cmd.flags() & com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_FLAG_SPAWNER_FIT) != 0;
                            boolean fullbright = (cmd.flags() & com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_FLAG_FULLBRIGHT) != 0;
                            double lx = spawnerFit ? cmd.x() + 0.5d : cmd.x();
                            double ly = spawnerFit ? cmd.y() + 0.5d : cmd.y();
                            double lz = spawnerFit ? cmd.z() + 0.5d : cmd.z();
                            ent.setPosRaw(lx, ly, lz);
                            ent.setYRot(0.0f);
                            ent.setXRot(0.0f);
                            EntityRenderState rs = erd.extractEntity(ent, 0.0f);
                            if (rs == null) continue;
                            rs.lightCoords = resolvePackedLight(level, posScratch, lx, ly, lz, 0, 0, fullbright, true, false);
                            rs.shadowRadius = 0.0f;
                            rs.shadowPieces.clear();
                            if (rs instanceof LivingEntityRenderState lrs) {
                                lrs.bodyRot = 0.0f;
                                lrs.yRot = 0.0f;
                                lrs.xRot = 0.0f;
                            }
                            poseStack.pushPose();
                            try {
                                poseStack.translate(cmd.x() - camPos.x, cmd.y() - camPos.y, cmd.z() - camPos.z);
                                if (spawnerFit) {
                                    float maxDim = Math.max(ent.getBbWidth(), ent.getBbHeight());
                                    float fit = (maxDim > 1.0f ? SPAWNER_BASE_SCALE / maxDim : SPAWNER_BASE_SCALE) * cmd.scale();
                                    net.minecraft.client.renderer.blockentity.SpawnerRenderer.submitEntityInSpawner(
                                        poseStack, levelNodes, rs, erd, cmd.yawDeg(), fit, camera);
                                } else {
                                    if (cmd.yawDeg() != 0.0f) {
                                        poseStack.rotateDegrees(com.mojang.math.Axis.YP, cmd.yawDeg());
                                    }
                                    if (cmd.pitchDeg() != 0.0f) {
                                        poseStack.rotateDegrees(com.mojang.math.Axis.XP, cmd.pitchDeg());
                                    }
                                    poseStack.scale(cmd.scale(), cmd.scale(), cmd.scale());
                                    erd.submit(rs, camera, 0.0d, 0.0d, 0.0d, poseStack, levelNodes);
                                }
                                levelCount++;
                            } finally {
                                poseStack.popPose();
                            }
                        } catch (RuntimeException ex) {
                            if (!warnedEntityFail && runtime != null) {
                                warnedEntityFail = true;
                                runtime.diagnostics().warn(
                                    "WORLD_ENTITY_DRAW_FAIL",
                                    "Failed rendering world entity: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                            }
                        }
                    }
                }
            }

            if (levelCount == 0 && flatCount == 0 && gui3dCount == 0 && !hasBlockScenes) {
                return;
            }

            if (worldProjBuf == null) {
                worldProjBuf = new ProjectionMatrixBuffer("marrow_world_items_text");
            }
            if (hasBlockScenes) {
                Mc264BlockScene.flushWorldPost(this, mc, runtime, device, color, depth, camera, projection, worldProjBuf);
            }
            if (levelCount == 0 && flatCount == 0 && gui3dCount == 0) {
                return;
            }
            RenderSystem.backupProjectionMatrix();
            Matrix4fStack mv = RenderSystem.getModelViewStack();
            mv.pushMatrix();
            try {
                RenderSystem.setProjectionMatrix(worldProjBuf.getBuffer(projection), ProjectionType.PERSPECTIVE);
                CommandEncoder encoder = device.createCommandEncoder();
                if (flatCount > 0) {
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_FLAT);
                    executeNodes(encoder, frd, flatNodes, color, depth, "marrow_world_items_flat");
                }
                if (gui3dCount > 0) {
                    // Y-up view-space 3D block items: LEVEL lights from above (+Y) and both +/-Z sides.
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    executeNodes(encoder, frd, gui3dNodes, color, depth, "marrow_world_items_3d");
                }
                mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                if (levelCount > 0) {
                    if (camera.viewRotationMatrix != null) {
                        mv.mul(camera.viewRotationMatrix);
                    }
                    executeNodes(encoder, frd, levelNodes, color, depth, "marrow_world_items_text");
                }
            } finally {
                mv.popMatrix();
                RenderSystem.restoreProjectionMatrix();
            }
        } catch (RuntimeException ex) {
            warnWorldFail(runtime, ex);
        } finally {
            worldItems.clear();
            worldTexts.clear();
            clearPendingWorldEntities();
            itemStateCursor = 0;
            blockStateCursor = 0;
        }
    }

    private static void executeNodes(
        CommandEncoder encoder, FeatureRenderDispatcher frd, SubmitNodeStorage nodes,
        GpuTextureView color, GpuTextureView depth, String label
    ) {
        try (FeatureRenderDispatcher.PreparedFrame prepared = frd.prepareFrame(nodes);
             RenderPass pass = encoder.createRenderPass(
                 () -> label,
                 RenderPassLayouts.COLOR_DEPTH,
                 color, Optional.empty(),
                 depth, OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            FeatureRenderDispatcher.renderAllFeatures(pass, prepared);
        }
    }

    /**
     * Returns {@code true} when the camera-space first-person hand pass should draw. Matches
     * {@code GameRenderer.renderItemInHand} (and {@link RenderpearlFrameAccel#maybeClear3dHudDepth})
     * plus detached-camera and capture hand suppression, while deliberately ignoring
     * {@code Gpu.set_hand_hidden(true)} so mods can replace the vanilla hand cleanly.
     */
    static boolean shouldRenderCameraSpacePass(
        boolean panoramic, boolean hasPlayer, boolean firstPerson, boolean sleeping,
        boolean hudHidden, boolean spectator, boolean detachedHideHand, boolean captureHideHand
    ) {
        return !panoramic && hasPlayer && firstPerson && !sleeping && !hudHidden && !spectator
            && !detachedHideHand && !captureHideHand;
    }

    /** Resolves {@code mainHand} against the local player's configured {@link HumanoidArm}. */
    static HumanoidArm resolvePlayerArm(HumanoidArm playerMainArm, boolean mainHand) {
        HumanoidArm base = playerMainArm != null ? playerMainArm : HumanoidArm.RIGHT;
        return mainHand ? base : base.getOpposite();
    }

    /**
     * Submits queued {@code Gpu.player_arm_draw} arms into {@code levelTarget} using vanilla's
     * {@link AvatarRenderer#submitRightHand} / {@link AvatarRenderer#submitLeftHand} (matching
     * {@code FirstPersonHandsAndItemsRenderer.submitPlayerHand} for skin, slim/wide model, and
     * sleeve layers), lit at {@code camera.pos}. Returns the number of submitted arms.
     */
    private int submitPlayerArms(
        Minecraft mc, ClientLevel level, CameraRenderState camera,
        PlayerRenderState player, Matrix4f invViewRot, SubmitNodeCollector levelTarget
    ) {
        if (playerArms.isEmpty()) return 0;
        AvatarRenderState avatar = player.avatarRenderState;
        if (avatar == null || avatar.isInvisible || avatar.skin == null || avatar.skin.body() == null) {
            return 0;
        }
        Identifier skinTex = avatar.skin.body().texturePath();
        EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
        if (skinTex == null || erd == null) return 0;
        AvatarRenderer<?> renderer = erd.getRenderer(avatar);
        if (renderer == null) return 0;

        HumanoidArm playerMainArm = avatar.mainArm != null
            ? avatar.mainArm
            : (mc.player != null ? mc.player.getMainArm() : HumanoidArm.RIGHT);
        Vec3 camPos = camera.pos;
        int armLight = resolvePackedLight(
            level, posScratch, camPos.x, camPos.y, camPos.z, 0, 0, false, true, false);

        int submitted = 0;
        for (int i = 0, n = playerArms.size(); i < n; i++) {
            PlayerArm arm = playerArms.get(i);
            HumanoidArm side = resolvePlayerArm(playerMainArm, arm.mainHand());
            quatScratch.set(arm.qx(), arm.qy(), arm.qz(), arm.qw()).normalize();
            poseStack.pushPose();
            try {
                if (invViewRot != null) {
                    poseStack.mulPose(invViewRot);
                }
                poseStack.translate(arm.x(), arm.y(), arm.z());
                poseStack.rotate(quatScratch);
                poseStack.scale(arm.sx(), arm.sy(), arm.sz());
                if (side == HumanoidArm.RIGHT) {
                    renderer.submitRightHand(poseStack, levelTarget, armLight, skinTex, avatar.showRightSleeve);
                } else {
                    renderer.submitLeftHand(poseStack, levelTarget, armLight, skinTex, avatar.showLeftSleeve);
                }
                submitted++;
            } finally {
                poseStack.popPose();
            }
        }
        // AvatarRenderer.submitHand sets both leftSleeve.visible and rightSleeve.visible to the
        // single arm's flag while submitModelPart retains the ModelPart lazily until prepareFrame.
        // Restore each sleeve independently so drawing both arms in one pass honors asymmetric toggles.
        if (submitted > 0) {
            PlayerModel model = renderer.getModel();
            if (model != null) {
                model.rightSleeve.visible = avatar.showRightSleeve;
                model.leftSleeve.visible = avatar.showLeftSleeve;
            }
        }
        return submitted;
    }

    /**
     * Renders queued {@link WorldRenderCodec#SPACE_CAMERA} items and {@code Gpu.player_arm_draw}
     * arms right after {@code GameRenderer.renderItemInHand} inside {@code render3dHud}, using the
     * already-bound unscaled {@code hudFov} projection and cleared 3D HUD {@code depthView} with no
     * vanilla hand swing, bob, hurt tilt, or equip offset. Still draws when
     * {@code Gpu.set_hand_hidden(true)} is active.
     */
    public void flushCameraSpace(
        Minecraft mc, HostCoreRuntime runtime,
        CameraRenderState camera, PlayerRenderState player, GpuTextureView depthView
    ) {
        if (cameraItems.isEmpty() && playerArms.isEmpty()) {
            return;
        }
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null
                || camera == null || camera.pos == null || player == null || depthView == null) {
                return;
            }
            GameRenderState grs = mc.gameRenderer.gameRenderState();
            if (grs == null || grs.optionsRenderState == null
                || grs.optionsRenderState.cameraType == null || grs.guiRenderState == null) {
                return;
            }
            boolean sleeping = camera.entityRenderState != null && camera.entityRenderState.isSleeping;
            boolean spectator = mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SPECTATOR;
            if (!shouldRenderCameraSpacePass(
                camera.isPanoramicMode, player.hasPlayer,
                grs.optionsRenderState.cameraType.isFirstPerson(),
                sleeping, grs.guiRenderState.isHudHidden, spectator,
                Mc264DetachedCamera.shouldHideHand(), Mc264FrameReadback.shouldHideHand())) {
                return;
            }
            GpuDevice device = RenderSystem.tryGetDevice();
            RenderTarget rt = mc.gameRenderer.mainRenderTarget();
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            if (device == null || rt == null || frd == null) return;
            GpuTextureView color = rt.getColorTextureView();
            if (color == null) return;
            ItemModelResolver imr = cameraItems.isEmpty() ? null : mc.getItemModelResolver();

            boolean hasViewRot = camera.viewRotationMatrix != null
                && Math.abs(camera.viewRotationMatrix.determinant()) > 1.0e-6f;
            Matrix4f invViewRot = hasViewRot ? camera.viewRotationMatrix.invert(invViewRotScratch) : null;

            ClientLevel level = mc.level;
            ensureNodes();
            levelNodes.setUseImprovedTransparency(false);
            flatNodes.setUseImprovedTransparency(false);
            gui3dNodes.setUseImprovedTransparency(false);
            itemStateCursor = 0;
            blockStateCursor = 0;

            int levelCount = 0;
            int flatCount = 0;
            int gui3dCount = 0;
            if (imr != null) {
                for (int i = 0, n = cameraItems.size(); i < n; i++) {
                    switch (submitItem(cameraItems.get(i), mc, imr, level, camera, levelNodes, true, invViewRot)) {
                        case LEVEL -> levelCount++;
                        case FLAT -> flatCount++;
                        case GUI_3D -> gui3dCount++;
                        case NONE -> { }
                    }
                }
            }
            levelCount += submitPlayerArms(mc, level, camera, player, invViewRot, levelNodes);
            if (levelCount == 0 && flatCount == 0 && gui3dCount == 0) {
                return;
            }

            Matrix4fStack mv = RenderSystem.getModelViewStack();
            mv.pushMatrix();
            boolean changedLighting = false;
            try {
                CommandEncoder encoder = device.createCommandEncoder();
                if (flatCount > 0) {
                    changedLighting = true;
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_FLAT);
                    executeNodes(encoder, frd, flatNodes, color, depthView, "marrow_camera_items_flat");
                }
                if (gui3dCount > 0) {
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    changedLighting = false;
                    executeNodes(encoder, frd, gui3dNodes, color, depthView, "marrow_camera_items_3d");
                }
                if (changedLighting) {
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    changedLighting = false;
                }
                if (levelCount > 0) {
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    if (hasViewRot) {
                        mv.mul(camera.viewRotationMatrix);
                    }
                    executeNodes(encoder, frd, levelNodes, color, depthView, "marrow_camera_hand");
                }
            } finally {
                if (changedLighting) {
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                }
                mv.popMatrix();
            }
        } catch (RuntimeException ex) {
            // Drop potentially half-populated node storages so a failed frame cannot leak into the next.
            levelNodes = null;
            flatNodes = null;
            gui3dNodes = null;
            warnWorldFail(runtime, ex);
        } finally {
            cameraItems.clear();
            playerArms.clear();
            itemStateCursor = 0;
            blockStateCursor = 0;
        }
    }

    /**
     * Submits queued first-person held-item sub-items (for example cooking food in a held skillet)
     * directly inside {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem}'s {@link PoseStack}.
     */
    public void onFirstPersonItemSubmit(
        Minecraft mc, HostCoreRuntime runtime,
        InteractionHand hand, PoseStack handPose, SubmitNodeCollector collector, int handLight
    ) {
        ArrayList<WorldItem> list = hand == InteractionHand.OFF_HAND ? offHandItems : mainHandItems;
        if (list.isEmpty() || mc == null || mc.level == null || handPose == null || collector == null) {
            return;
        }
        ItemModelResolver imr = mc.getItemModelResolver();
        if (imr == null) {
            list.clear();
            return;
        }
        try {
            for (int i = 0, n = list.size(); i < n; i++) {
                WorldItem wi = list.get(i);
                boolean isBlock = (wi.flags() & WorldRenderCodec.ITEM_FLAG_BLOCK_STATE) != 0;
                ItemStackRenderState state = null;
                BlockModelRenderState blockState = null;
                if (isBlock) {
                    BlockModelResolver bmr = resolveBlockModelResolver(mc);
                    BlockState bs = bmr != null ? resolveBlockState(wi.itemHash(), wi.metaId()) : null;
                    if (bs == null) continue;
                    blockState = new BlockModelRenderState();
                    bmr.update(blockState, bs, DisplayRenderer.BLOCK_DISPLAY_CONTEXT);
                    if (blockState.isEmpty()) continue;
                } else {
                    ItemStack stack = lookupStack(wi.itemHash(), wi.metaId());
                    if (stack.isEmpty()) continue;
                    state = new ItemStackRenderState();
                    int seed = (int) (wi.itemHash() ^ (wi.itemHash() >>> 32)) ^ wi.metaId();
                    imr.updateForTopItem(state, stack, mapDisplayContext(wi.displayCtx()), mc.level, mc.player, seed);
                    if (state.isEmpty()) continue;
                }

                int light;
                if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_FULLBRIGHT) != 0) {
                    light = LightCoordsUtil.FULL_BRIGHT;
                } else if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT) != 0) {
                    if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_MIN_LIGHT) != 0) {
                        light = LightCoordsUtil.pack(
                            Math.max(LightCoordsUtil.block(handLight), wi.blockLight()),
                            Math.max(LightCoordsUtil.sky(handLight), wi.skyLight()));
                    } else {
                        light = handLight;
                    }
                } else {
                    light = LightCoordsUtil.pack(wi.blockLight(), wi.skyLight());
                }

                quatScratch.set(wi.qx(), wi.qy(), wi.qz(), wi.qw()).normalize();
                handPose.pushPose();
                try {
                    handPose.translate(wi.x(), wi.y(), wi.z());
                    handPose.rotate(quatScratch);
                    handPose.scale(wi.sx(), wi.sy(), wi.sz());
                    if (isBlock) {
                        if ((wi.flags() & WorldRenderCodec.ITEM_FLAG_BLOCK_CORNER_ORIGIN) == 0) {
                            handPose.translate(-0.5f, -0.5f, -0.5f);
                        }
                        blockState.submit(handPose, collector, light, OverlayTexture.NO_OVERLAY, 0);
                    } else {
                        state.submit(handPose, collector, light, OverlayTexture.NO_OVERLAY, 0);
                    }
                } finally {
                    handPose.popPose();
                }
            }
        } catch (RuntimeException ex) {
            if (!warnedWorldFail && runtime != null) {
                warnedWorldFail = true;
                runtime.diagnostics().warn(
                    "HAND_SUB_ITEM_FAIL",
                    "Failed rendering held-item sub-item: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        } finally {
            list.clear();
        }
    }

    private EntityType<?> resolveEntityType(long typeHash) {
        if (typeHash == 0L) return null;
        int sz = BuiltInRegistries.ENTITY_TYPE.size();
        if (sz != indexedEntityTypeCount) {
            entityTypeByHash.clear();
            for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
                Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                if (key != null) {
                    entityTypeByHash.put(Xxh64.hash(key.toString()), type);
                }
            }
            indexedEntityTypeCount = sz;
        }
        return entityTypeByHash.get(typeHash);
    }

    private Entity resolvePreviewEntity(ClientLevel level, long entityBits, long typeHash) {
        if (level == null) return null;
        if (previewEntityLevel != level) {
            previewEntities.clear();
            previewEntityLevel = level;
        }
        if (entityBits != 0L && liveEntityResolver != null) {
            Entity live = liveEntityResolver.apply(entityBits);
            if (live != null && !live.isRemoved() && live.level() == level) {
                return live;
            }
        }
        if (typeHash == 0L) return null;
        Entity cached = previewEntities.get(typeHash);
        if (cached != null) return cached;
        EntityType<?> type = resolveEntityType(typeHash);
        if (type == null || type == net.minecraft.world.entity.EntityTypes.PLAYER) return null;
        Entity created = type.create(level, EntitySpawnReason.LOAD);
        if (created == null) return null;
        created.setId(-1);
        previewEntities.put(typeHash, created);
        return created;
    }

    private GuiRenderer ensureEntityGuiRenderer(FeatureRenderDispatcher frd, EntityRenderDispatcher erd) {
        if (entityGuiRenderer == null || boundFrd != frd || boundErd != erd) {
            if (entityGuiRenderer != null) {
                entityGuiRenderer.close();
            }
            entityGuiState = new GuiRenderState();
            entityGuiRenderer = new GuiRenderer(entityGuiState, frd, List.of(
                new GuiEntityRenderer(erd), new Mc264BlockScene.BlockScenePipRenderer()));
            boundFrd = frd;
            boundErd = erd;
        }
        return entityGuiRenderer;
    }

    /**
     * Renders queued {@code Ui.entity} and {@code Ui.block_scene} 3D previews after base
     * {@code ui48} panels and before elevated {@code ui48} overlay layers (popovers, dragged
     * stacks, tooltips) and {@code /screenshot} readback, using
     * {@link EntityRenderDispatcher#extractEntity} and {@link GuiGraphicsExtractor#entity}.
     */
    public void flushUiEntities(Minecraft mc, HostCoreRuntime runtime) {
        boolean hasUiScenes = Mc264BlockScene.hasPendingUiScenes();
        if (uiEntities.isEmpty() && !hasUiScenes) return;
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null) return;
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (frd == null || erd == null) return;
            GuiRenderer gr = ensureEntityGuiRenderer(frd, erd);
            float pt = mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;

            RenderSystem.backupProjectionMatrix();
            try {
                for (int i = 0, n = uiEntities.size(); i < n; i++) {
                    UiEntity cmd = uiEntities.get(i);
                    int x0 = Math.round(cmd.rx());
                    int y0 = Math.round(cmd.ry());
                    int x1 = Math.round(cmd.rx() + cmd.rw());
                    int y1 = Math.round(cmd.ry() + cmd.rh());
                    int bw = x1 - x0;
                    int bh = y1 - y0;
                    if (bw <= 0 || bh <= 0 || bw > MAX_PIP_GUI_DIM || bh > MAX_PIP_GUI_DIM) continue;
                    int sx0 = Math.max(x0, (int) Math.floor(cmd.cx()));
                    int sy0 = Math.max(y0, (int) Math.floor(cmd.cy()));
                    int sx1 = Math.min(x1, (int) Math.ceil(cmd.cx() + cmd.cw()));
                    int sy1 = Math.min(y1, (int) Math.ceil(cmd.cy() + cmd.ch()));
                    if (sx1 <= sx0 || sy1 <= sy0) continue;

                    try {
                        Entity ent = resolvePreviewEntity(mc.level, cmd.entityBits(), cmd.typeHash());
                        if (ent == null) continue;
                        EntityRenderState state = erd.extractEntity(ent, pt);
                        if (state == null) continue;
                        prepareGuiEntityState(state);

                        float effScale = computeEntityScale(
                            cmd.scale(), bw, bh, state.boundingBoxWidth, state.boundingBoxHeight);
                        // Positive pitchDeg looks slightly down from above (matching Minecraft camera pitch).
                        Quaternionf camRot = new Quaternionf()
                            .rotateX((float) Math.toRadians(-cmd.pitchDeg()))
                            .rotateY((float) Math.toRadians(cmd.yawDeg()));
                        Quaternionf rot = new Quaternionf().rotateZ((float) Math.PI).mul(camRot);
                        Vector3f offset = new Vector3f(0.0f, state.boundingBoxHeight * 0.5f, 0.0f);

                        entityGuiState.reset();
                        GuiGraphicsExtractor extractor = new GuiGraphicsExtractor(mc, entityGuiState, 0, 0);
                        extractor.enableScissor(sx0, sy0, sx1, sy1);
                        extractor.entity(state, effScale, offset, rot, camRot, x0, y0, x1, y1);
                        extractor.disableScissor();
                        // Render each entity separately because GuiEntityRenderer owns one PiP texture.
                        gr.render();
                    } catch (RuntimeException ex) {
                        if (entityGuiState != null) entityGuiState.reset();
                        if (!warnedEntityFail && runtime != null) {
                            warnedEntityFail = true;
                            runtime.diagnostics().warn(
                                "UI_ENTITY_RENDER_FAIL",
                                "Failed rendering Ui.entity preview: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                        }
                    }
                }
                if (hasUiScenes) {
                    Mc264BlockScene.flushUiScenes(this, mc, runtime, gr, entityGuiState);
                }
                gr.endFrame();
            } finally {
                RenderSystem.restoreProjectionMatrix();
            }
        } finally {
            uiEntities.clear();
        }
    }

    /** Drops any unconsumed per-frame commands (for example hand sub-items while the hand is hidden). */
    public void endFrame() {
        worldItems.clear();
        mainHandItems.clear();
        offHandItems.clear();
        cameraItems.clear();
        playerArms.clear();
        worldTexts.clear();
        uiEntities.clear();
        clearPendingWorldEntities();
        itemStateCursor = 0;
        blockStateCursor = 0;
        Mc264BlockScene.endFrame();
    }

    /** Clears queued commands and level-scoped caches on world change or disconnect. */
    public void reset() {
        endFrame();
        stackCache.clear();
        previewEntities.clear();
        previewEntityLevel = null;
        itemStatePool.clear();
        blockStatePool.clear();
        warnedWorldFail = false;
        warnedEntityFail = false;
        warnedEntityPhaseLate = false;
        Mc264BlockScene.reset();
    }

    @Override
    public void close() {
        reset();
        Mc264BlockScene.close();
        entityTypeByHash.clear();
        indexedEntityTypeCount = -1;
        blockByHash.clear();
        indexedBlockCount = -1;
        blockModelResolver = null;
        boundModelManager = null;
        if (entityGuiRenderer != null) {
            entityGuiRenderer.close();
            entityGuiRenderer = null;
        }
        entityGuiState = null;
        boundFrd = null;
        boundErd = null;
        if (worldProjBuf != null) {
            worldProjBuf.close();
            worldProjBuf = null;
        }
    }
}
