package com.marrow.mc264;

import com.marrow.hostcore.DualSpscRing;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.InputDpiNormalizer;
import com.marrow.hostcore.OffHeapRegion;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.nio.file.Path;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Direct-compiled, zero-reflection Minecraft {@code 26.4.1} host adapter.
 *
 * <p>Static entrypoints are invoked by {@link com.marrow.hostcore.Mc264Hooks}. Minecraft API
 * changes on future releases surface directly as {@code javac} errors instead of runtime
 * {@code MVMAP} or {@code MethodHandle} failures.
 */
public final class Mc264Adapter {
    private static volatile Mc264Adapter active;

    private final HostCoreRuntime runtime;
    private volatile Minecraft client;
    private volatile MinecraftServer server;
    private volatile boolean marrowScreenOpen;
    private int lastFbWidth;
    private int lastFbHeight;

    public Mc264Adapter(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    public static Mc264Adapter active() {
        return active;
    }

    public HostCoreRuntime runtime() {
        return runtime;
    }

    public Minecraft client() {
        return client;
    }

    public MinecraftServer server() {
        return server;
    }

    public void install() {
        runtime.setBlockDefIdResolver(obj -> {
            if (obj instanceof MarrowBlock mb) {
                return mb.wireDefId();
            }
            if (obj instanceof BlockState bs && bs.getBlock() instanceof MarrowBlock mb) {
                return mb.wireDefId();
            }
            return 0;
        });
        runtime.setClientCommandListener(new HostCoreRuntime.ClientCommandListener() {
            @Override
            public void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {
                handleOpenScreen(open);
            }

            @Override
            public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                return opcode == HostAbi.CMD_OPEN_SCREEN;
            }
        });
        active = this;
    }

    public void uninstall() {
        runtime.setClientCommandListener(null);
        marrowScreenOpen = false;
        if (active == this) {
            active = null;
        }
        client = null;
        server = null;
    }

    private void handleOpenScreen(boolean open) {
        this.marrowScreenOpen = open;
        Minecraft mc = this.client;
        syncScreenOpenFlag(mc);
        if (mc != null && mc.mouseHandler != null) {
            if (open) {
                mc.mouseHandler.releaseMouse();
            } else if (mc.gui == null || mc.gui.screen() == null) {
                mc.mouseHandler.grabMouse();
            }
        }
    }

    private void syncScreenOpenFlag(Minecraft mc) {
        OffHeapRegion frame = runtime.hostFrame();
        if (frame != null && frame.address() != 0L) {
            boolean vanillaOpen = mc != null && mc.gui != null && mc.gui.screen() != null;
            frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, (vanillaOpen || marrowScreenOpen) ? 1 : 0);
        }
    }

    /** Maps a {@link Level}'s dimension key to Marrow's compact integer dimension ID. */
    public static int dimensionId(Level level) {
        if (level == null) {
            return 0;
        }
        ResourceKey<Level> key = level.dimension();
        if (Level.OVERWORLD.equals(key)) {
            return 0;
        }
        if (Level.NETHER.equals(key)) {
            return -1;
        }
        if (Level.END.equals(key)) {
            return 1;
        }
        return key.identifier().toString().hashCode();
    }

    /** Registers a typed {@link MarrowBlock} and initializes its {@link BlockState} caches. */
    public MarrowBlock registerBlock(
        int defId,
        String id,
        BlockBehaviour.Properties props,
        boolean signalSource,
        VoxelShape outline,
        VoxelShape collision
    ) {
        ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, Identifier.parse(id));
        MarrowBlock block = new MarrowBlock(defId, props.setId(key), signalSource, outline, collision, runtime);
        Registry.register(BuiltInRegistries.BLOCK, key, block);
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            state.initCache();
        }
        return block;
    }

    /** Registers a typed {@link MarrowItem}. */
    public MarrowItem registerItem(int defId, String id, Item.Properties props) {
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.parse(id));
        MarrowItem item = new MarrowItem(defId, props.setId(key), runtime);
        return Registry.register(BuiltInRegistries.ITEM, key, item);
    }

    /** Registers a typed {@link MarrowBlockItem} paired with an already-registered {@link Block}. */
    public MarrowBlockItem registerBlockItem(int defId, String id, Block block, Item.Properties props) {
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.parse(id));
        MarrowBlockItem item = new MarrowBlockItem(defId, block, props.setId(key).useBlockDescriptionPrefix());
        return Registry.register(BuiltInRegistries.ITEM, key, item);
    }

    // -----------------------------------------------------------------------
    // Static hook entrypoints called by Mc264Hooks
    // -----------------------------------------------------------------------

    public static void onBeforeRegistryFreeze() {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.runtime.ensureContentLoaded();
        if (ad.runtime.isDedicatedServer()) {
            ad.runtime.ensureServerInitialized();
        }
    }

    public static void onClientInit(Minecraft mc) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.client = mc;
        ad.runtime.setClientInstance(mc);
    }

    public static void onClientTick(Minecraft mc) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.client = mc;
        if (mc.level != null) {
            ad.runtime.setClientDimension(dimensionId(mc.level));
        }
        Window win = mc.getWindow();
        if (win != null) {
            int w = win.getWidth();
            int h = win.getHeight();
            if (w != ad.lastFbWidth || h != ad.lastFbHeight) {
                ad.lastFbWidth = w;
                ad.lastFbHeight = h;
                ad.runtime.onResize(mc, w, h);
            }
        }
        ad.syncScreenOpenFlag(mc);
        ad.runtime.onClientTick(mc, HostAbi.MC_26_4_1);
    }

    public static void onClientClose(Minecraft mc) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.runtime.shutdown();
    }

    public static void onFrameBegin() {
        Mc264Adapter ad = active;
        if (ad != null) {
            ad.runtime.onFrameBegin(ad.client);
        }
    }

    public static void onWorldPost() {
        Mc264Adapter ad = active;
        if (ad != null) {
            ad.runtime.onWorldPost();
        }
    }

    public static void onFrameEnd() {
        Mc264Adapter ad = active;
        if (ad != null) {
            ad.runtime.onFrameEnd(ad.client);
        }
    }

    public static void onGuiExtract(Gui gui, boolean renderLevel, boolean hideGui) {
        Mc264Adapter ad = active;
        if (ad != null && !hideGui) {
            ad.runtime.onHud2d(gui, 0.0f, HostAbi.MC_26_4_1);
        }
    }

    public static boolean onKeyPress(long window, int action, KeyEvent event) {
        Mc264Adapter ad = active;
        if (ad == null || event == null) {
            return false;
        }
        int wireKey = event.isEscape() ? InputDpiNormalizer.KEY_ESCAPE : event.key();
        int wireAction = action == InputConstants.REPEAT
            ? InputDpiNormalizer.KEY_ACTION_REPEAT
            : (action == InputConstants.PRESS
                ? InputDpiNormalizer.KEY_ACTION_PRESS
                : InputDpiNormalizer.KEY_ACTION_RELEASE);
        ad.runtime.pushClientEvent(HostAbi.EV_KEY, event.modifiers(), wireKey, wireAction, event.keycode());
        int out = ad.runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        ad.runtime.syncClientOutputs(out);
        ad.runtime.drainClientCommands();
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    public static boolean onCharTyped(long window, CharacterEvent event) {
        Mc264Adapter ad = active;
        if (ad == null || event == null) {
            return false;
        }
        ad.runtime.pushClientEvent(HostAbi.EV_CHAR, 0, event.codepoint(), 0, 0);
        return false;
    }

    public static boolean onMouseButton(long window, MouseButtonInfo info, int action) {
        Mc264Adapter ad = active;
        if (ad == null || info == null) {
            return false;
        }
        ad.runtime.pushClientEvent(HostAbi.EV_MOUSE_BTN, info.modifiers(), info.button(), action, 0);
        return false;
    }

    public static boolean onMouseScroll(long window, double dx, double dy) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return false;
        }
        ad.runtime.pushClientEvent(
            HostAbi.EV_SCROLL, 0, Float.floatToRawIntBits((float) dx), Float.floatToRawIntBits((float) dy), 0);
        return false;
    }

    public static void onMouseMove(long window, double x, double y, double dx, double dy) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        com.marrow.hostcore.OffHeapRegion frame = ad.runtime.hostFrame();
        if (frame != null) {
            frame.putFloat(HostAbi.HF_MOUSE_X, (float) x);
            frame.putFloat(HostAbi.HF_MOUSE_Y, (float) y);
        }
    }

    public static void onServerLoadLevel(MinecraftServer srv) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.server = srv;
        Path worldDir = srv.getWorldPath(LevelResource.ROOT);
        ad.runtime.onWorldLoad(worldDir);
    }

    public static void onServerTick(MinecraftServer srv) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.server = srv;
        ad.runtime.onServerTick(srv);
    }

    public static void onServerSave(MinecraftServer srv) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.runtime.onWorldSave(srv.getWorldPath(LevelResource.ROOT));
    }

    public static void onServerStop(MinecraftServer srv) {
        Mc264Adapter ad = active;
        if (ad == null) {
            return;
        }
        ad.runtime.onWorldSave(srv != null ? srv.getWorldPath(LevelResource.ROOT) : null);
        ad.runtime.onServerStop();
        ad.server = null;
    }

    public static boolean onCommand(CommandSourceStack source, String command) {
        Mc264Adapter ad = active;
        if (ad == null || command == null) {
            return false;
        }
        Entity entity = source != null ? source.getEntity() : null;
        return ad.runtime.dispatchCommandExec(entity != null ? entity.getId() : 0L, command);
    }

    public static boolean onLivingHurt(LivingEntity victim, ServerLevel level, DamageSource source, float amount) {
        Mc264Adapter ad = active;
        if (ad == null || victim == null) {
            return false;
        }
        Entity attacker = source != null ? source.getEntity() : null;
        return ad.runtime.dispatchCombatDamage(
            attacker != null ? attacker.getId() : 0L,
            victim.getId(),
            0L,
            amount,
            0
        );
    }

    public static boolean onServerCustomPayload(
        ServerCommonPacketListenerImpl listener,
        ServerboundCustomPayloadPacket packet
    ) {
        Mc264Adapter ad = active;
        if (ad == null || packet == null || !(packet.payload() instanceof MarrowPayload mp)) {
            return false;
        }
        long senderId = listener instanceof ServerGamePacketListenerImpl game ? game.player.getId() : 0L;
        byte[] data = mp.data();
        ad.runtime.pushNetC2s(senderId, mp.type().id().toString(), data, 0, data.length);
        return true;
    }

    public static boolean onClientCustomPayload(
        ClientCommonPacketListenerImpl listener,
        ClientboundCustomPayloadPacket packet
    ) {
        Mc264Adapter ad = active;
        if (ad == null || packet == null || !(packet.payload() instanceof MarrowPayload mp)) {
            return false;
        }
        byte[] data = mp.data();
        ad.runtime.pushNetS2c(mp.type().id().toString(), data, 0, data.length);
        return true;
    }

    public static void onPlayerJoin(ServerPlayer player) {
        Mc264Adapter ad = active;
        if (ad == null || player == null) {
            return;
        }
        if (ad.runtime.isDedicatedServer()) {
            ad.runtime.ensureServerInitialized();
        }
        ad.pushPlayerEvent(HostAbi.EV_PLAYER_JOIN, player);
        ad.runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
    }

    public static void onPlayerLeave(ServerPlayer player) {
        Mc264Adapter ad = active;
        if (ad == null || player == null) {
            return;
        }
        ad.pushPlayerEvent(HostAbi.EV_PLAYER_LEAVE, player);
        ad.runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE);
    }

    private void pushPlayerEvent(int kind, ServerPlayer player) {
        long entityId = Integer.toUnsignedLong(player.getId());
        int dim = dimensionId(player.level());
        byte[] rec = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
        HostCoreRuntime.encodeEventRecord(rec, 0, kind, 0, (int) entityId, (int) (entityId >>> 32), dim);
        DualSpscRing.DualDomainRings r = runtime.rings();
        if (r == null || r.serverEvent == null || !r.serverEvent.tryPush(rec, 0, rec.length)) {
            HostDiagRing diag = runtime.diagnostics();
            if (diag != null) {
                diag.warn("AD264_SERVER_EVENT_FULL", "Dropped server event kind=" + kind);
            }
        }
    }
}
