package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.phys.Vec3;

/**
 * Client-only dispatcher for {@link ClientMediaCodec} sync ops ({@code 600..603}), including the
 * bounded per-mod-slot looping/modulated/stoppable {@link SoundEvent} voice pool
 * ({@code Ui.play_client_sound_voice}) and {@code LocalPlayer} velocity prediction
 * ({@code InputWrite.local_player_set_velocity}).
 *
 * <p>Voices are strictly namespaced by {@code (modSlot, voiceId)} and capped at
 * {@link ClientMediaCodec#CLIENT_VOICE_MAX_PER_SLOT} ({@code 32}) active voices per slot. Both
 * looping and non-looping voices extend {@link AbstractTickableSoundInstance} so callers can
 * modulate gain, pitch, and 3D position or stop/replace a voice without overlap.
 *
 * <p>Looping and 3D world voices stop automatically when the game pauses; all voices stop on mod
 * disable, quarantine, unload, world swap, disconnect, and shutdown. {@link #clearSlot(int)} is
 * thread-safe so server-thread quarantine flushes never touch {@link SoundManager} off-thread.
 */
final class Mc264ClientVoices {
    /** Tickable client voice supporting both looping and non-looping modulated playback. */
    static final class ModClientVoice extends AbstractTickableSoundInstance {
        final int ownerSlot;
        final long voiceId;
        final boolean isLooping;
        final boolean isUi2d;

        ModClientVoice(
            int ownerSlot,
            long voiceId,
            SoundEvent event,
            SoundSource source,
            float volume,
            float pitch,
            boolean looping,
            boolean ui2d,
            double x,
            double y,
            double z
        ) {
            super(event, source, SoundInstance.createUnseededRandom());
            this.ownerSlot = ownerSlot;
            this.voiceId = voiceId;
            this.isLooping = looping;
            this.isUi2d = ui2d;
            this.looping = looping;
            this.delay = 0;
            this.relative = ui2d;
            this.attenuation = ui2d ? SoundInstance.Attenuation.NONE : SoundInstance.Attenuation.LINEAR;
            update(volume, pitch, x, y, z);
        }

        void update(float volume, float pitch, double x, double y, double z) {
            this.volume = clampFloat(volume, 0.0f, ClientMediaCodec.CLIENT_VOICE_MAX_VOLUME);
            this.pitch = clampFloat(pitch, 0.0f, ClientMediaCodec.CLIENT_VOICE_MAX_PITCH);
            this.x = this.isUi2d ? 0.0d : x;
            this.y = this.isUi2d ? 0.0d : y;
            this.z = this.isUi2d ? 0.0d : z;
        }

        void requestStop() {
            stop();
        }

        @Override
        public void tick() {
            // Gain, pitch, and position are updated via SOUND_UPDATE calls.
        }
    }

    /** Minimal audio sink abstraction so pool/cap/isolation/pause rules are unit-testable without OpenAL. */
    interface VoiceSink {
        void play(ModClientVoice voice);
        void stop(ModClientVoice voice);
        boolean isActive(ModClientVoice voice);
    }

    private static final Object LOCK = new Object();
    private static final HashMap<Integer, HashMap<Long, ModClientVoice>> BY_SLOT = new HashMap<>();
    private static final ConcurrentLinkedQueue<ModClientVoice> PENDING_STOP = new ConcurrentLinkedQueue<>();
    private static volatile boolean hasAnyVoices;
    private static long lastCreativeOverrideEpoch;

    private Mc264ClientVoices() {}

    private static float clampFloat(float v, float lo, float hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }

    private static VoiceSink sinkFor(SoundManager sm) {
        return new VoiceSink() {
            @Override
            public void play(ModClientVoice voice) {
                sm.play(voice);
            }

            @Override
            public void stop(ModClientVoice voice) {
                sm.stop(voice);
            }

            @Override
            public boolean isActive(ModClientVoice voice) {
                return sm.isActive(voice);
            }
        };
    }

    /** Dispatches client-only {@link ClientMediaCodec} sync calls (no client types in signature). */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (op == ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT) {
            if (in == null || inLen != 4 || out == null || outCap < 1) {
                return -1;
            }
            int slot = PlayerOpsCodec.le32(in, 0);
            clearSlot(slot);
            Mc264CreativeVariants.clearSlot(slot);
            Mc264FrameReadback.clearSlot(slot);
            Mc264HeldCanvas.clearSlot(slot);
            Mc264ItemDisplay.clearPotionColorsForSlot(slot);
            out[0] = 1;
            return 1;
        }
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()) {
            return -1;
        }
        return switch (op) {
            case ClientMediaCodec.SYNC_OP_CREATIVE_TAB_SET_STACKS ->
                Mc264CreativeVariants.handleSyncSetStacks(ad, in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CLIENT_SOUND_VOICE ->
                syncClientSoundVoice(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_SET_VELOCITY ->
                syncLocalPlayerSetVelocity(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CAPTURE_WORLD_REQUEST ->
                Mc264FrameReadback.handleSyncCaptureRequest(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CAPTURE_WORLD_POLL ->
                Mc264FrameReadback.handleSyncCapturePoll(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_LOOK_SENSITIVITY ->
                Mc264FrameReadback.handleSyncSetLookSensitivity(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_HELD_CANVAS ->
                Mc264HeldCanvas.handleSyncSetHeldCanvas(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_ITEM_FRAME_CANVAS ->
                Mc264HeldCanvas.handleSyncSetItemFrameCanvas(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_POTION_COLOR_OVERRIDE ->
                Mc264ItemDisplay.handleSyncSetPotionColorOverride(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_NARRATE ->
                syncNarrate(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DROP_HELD ->
                syncLocalPlayerDropHeld(ad.clientInstance(), in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int syncClientSoundVoice(
        Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != ClientMediaCodec.CLIENT_VOICE_SYNC_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long soundHash = PlayerOpsCodec.le64(in, 4);
        long voiceId = PlayerOpsCodec.le64(in, 12);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 20));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 28));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 36));
        float volume = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 44));
        float pitch = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 48));
        int srcOrd = in[52] & 0xFF;
        int pad = in[53] & 0xFF;
        int flags = (in[54] & 0xFF) | ((in[55] & 0xFF) << 8);
        SoundSource[] sources = SoundSource.values();
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || pad != 0
            || srcOrd >= sources.length
            || (flags & ~ClientMediaCodec.CLIENT_VOICE_FLAG_MASK) != 0
            || !Float.isFinite(volume) || !Float.isFinite(pitch)
            || volume < 0.0f || pitch < 0.0f
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        SoundManager sm = mc.getSoundManager();
        if (sm == null) {
            out[0] = 0;
            return 1;
        }
        drainPendingStops(sm);
        boolean ok = applyVoiceCommand(
            modSlot,
            voiceId,
            soundHash,
            () -> ad.resolveSoundByHash(soundHash),
            sources[srcOrd],
            volume,
            pitch,
            flags,
            x,
            y,
            z,
            mc.isPaused(),
            sinkFor(sm)
        );
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Core voice-pool state transition (package-private for deterministic unit tests). */
    static boolean applyVoiceCommand(
        int modSlot,
        long voiceId,
        long soundHash,
        java.util.function.Supplier<SoundEvent> resolver,
        SoundSource source,
        float volume,
        float pitch,
        int flags,
        double x,
        double y,
        double z,
        boolean paused,
        VoiceSink sink
    ) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS || sink == null) {
            return false;
        }
        boolean stop = (flags & HostAbi.SOUND_STOP) != 0;
        boolean loop = (flags & HostAbi.SOUND_LOOP) != 0;
        boolean update = (flags & HostAbi.SOUND_UPDATE) != 0;
        boolean ui2d = (flags & HostAbi.SOUND_UI_2D) != 0;

        if (stop) {
            if (voiceId == 0L) {
                List<ModClientVoice> removed = removeAllForSlot(modSlot);
                for (ModClientVoice v : removed) {
                    v.requestStop();
                    sink.stop(v);
                }
                return true;
            }
            ModClientVoice prev;
            synchronized (LOCK) {
                HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                prev = map != null ? map.remove(Long.valueOf(voiceId)) : null;
                if (map != null && map.isEmpty()) {
                    BY_SLOT.remove(Integer.valueOf(modSlot));
                }
                hasAnyVoices = !BY_SLOT.isEmpty();
            }
            if (prev != null) {
                prev.requestStop();
                sink.stop(prev);
            }
            return true;
        }

        if (voiceId == 0L) {
            return false;
        }

        if (paused && (loop || !ui2d)) {
            return false;
        }

        if (update) {
            ModClientVoice existing;
            synchronized (LOCK) {
                HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                existing = map != null ? map.get(Long.valueOf(voiceId)) : null;
            }
            if (existing != null && !existing.isStopped() && sink.isActive(existing)) {
                existing.update(volume, pitch, x, y, z);
                return true;
            }
            if (existing != null) {
                synchronized (LOCK) {
                    HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                    if (map != null && map.get(Long.valueOf(voiceId)) == existing) {
                        map.remove(Long.valueOf(voiceId));
                        if (map.isEmpty()) {
                            BY_SLOT.remove(Integer.valueOf(modSlot));
                        }
                        hasAnyVoices = !BY_SLOT.isEmpty();
                    }
                }
            }
            if (!loop) {
                return false;
            }
        }

        if (soundHash == 0L || resolver == null) {
            return false;
        }
        SoundEvent event = resolver.get();
        if (event == null) {
            return false;
        }

        ModClientVoice replaced = null;
        ModClientVoice created = new ModClientVoice(
            modSlot, voiceId, event, source, volume, pitch, loop, ui2d, x, y, z
        );
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
            if (map != null) {
                // Prune finished non-looping voices before checking the per-slot cap.
                Iterator<Map.Entry<Long, ModClientVoice>> it = map.entrySet().iterator();
                while (it.hasNext()) {
                    ModClientVoice v = it.next().getValue();
                    if (v.isStopped() || !sink.isActive(v)) {
                        it.remove();
                    }
                }
                replaced = map.get(Long.valueOf(voiceId));
                if (replaced == null && map.size() >= ClientMediaCodec.CLIENT_VOICE_MAX_PER_SLOT) {
                    return false;
                }
            } else {
                map = new HashMap<>();
                BY_SLOT.put(Integer.valueOf(modSlot), map);
            }
            map.put(Long.valueOf(voiceId), created);
            hasAnyVoices = true;
        }
        if (replaced != null) {
            replaced.requestStop();
            sink.stop(replaced);
        }
        sink.play(created);
        return true;
    }

    private static int syncLocalPlayerSetVelocity(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.LOCAL_VEL_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        float vx = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 0));
        float vy = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        float vz = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        int flags = PlayerOpsCodec.le32(in, 12);
        if (!Float.isFinite(vx) || !Float.isFinite(vy) || !Float.isFinite(vz)
            || !ClientMediaCodec.isValidLocalVelFlags(flags)) {
            return -1;
        }
        if (mc == null || !mc.isSameThread() || mc.level == null || mc.isPaused()) {
            out[0] = 0;
            return 1;
        }
        LocalPlayer player = mc.player;
        if (player == null) {
            out[0] = 0;
            return 1;
        }
        if ((flags & ClientMediaCodec.LOCAL_VEL_STOP_FALL_FLYING) != 0 && player.isFallFlying()) {
            player.stopFallFlying();
        }
        if ((flags & ClientMediaCodec.LOCAL_VEL_RESET_FALL_DISTANCE) != 0) {
            player.resetFallDistance();
        }
        if ((flags & ClientMediaCodec.LOCAL_VEL_SET) != 0) {
            player.setDeltaMovement(
                ClientMediaCodec.clampVelocity(vx),
                ClientMediaCodec.clampVelocity(vy),
                ClientMediaCodec.clampVelocity(vz)
            );
        } else if ((flags & ClientMediaCodec.LOCAL_VEL_ADD) != 0) {
            Vec3 cur = player.getDeltaMovement();
            player.setDeltaMovement(
                ClientMediaCodec.clampVelocity(cur.x + ClientMediaCodec.clampVelocity(vx)),
                ClientMediaCodec.clampVelocity(cur.y + ClientMediaCodec.clampVelocity(vy)),
                ClientMediaCodec.clampVelocity(cur.z + ClientMediaCodec.clampVelocity(vz))
            );
        }
        out[0] = 1;
        return 1;
    }

    /** Pure player-state eligibility check for {@link ClientMediaCodec#SYNC_OP_LOCAL_PLAYER_DROP_HELD}. */
    static boolean canPlayerDropHeld(boolean removed, boolean alive, boolean spectator, boolean heldEmpty) {
        return !removed && alive && !spectator && !heldEmpty;
    }

    /**
     * Drops one item or the entire selected hotbar stack on the client thread via vanilla
     * {@link MultiPlayerGameMode#dropItem(LocalPlayer, boolean)}, which removes from the selected
     * slot, calls {@code ensureHasSentCarriedItem()}, sends {@code ServerboundPlayerActionPacket}
     * ({@code DROP_ALL_ITEMS} or {@code DROP_ITEM}), and swings {@code MAIN_HAND}.
     */
    static boolean applyDropHeld(LocalPlayer player, MultiPlayerGameMode gameMode, boolean entire) {
        if (player == null || gameMode == null) {
            return false;
        }
        Inventory inv = player.getInventory();
        boolean heldEmpty = inv == null || inv.getSelectedItem().isEmpty();
        if (!canPlayerDropHeld(player.isRemoved(), player.isAlive(), player.isSpectator(), heldEmpty)) {
            return false;
        }
        gameMode.dropItem(player, entire);
        return true;
    }

    static int syncLocalPlayerDropHeld(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.DROP_HELD_REQ_BYTES
            || in.length < ClientMediaCodec.DROP_HELD_REQ_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int entireByte = in[0] & 0xFF;
        if (entireByte > 1) {
            return -1;
        }
        out[0] = 0;
        if (mc == null || !mc.isSameThread()) {
            return 1;
        }
        if (mc.level == null || mc.getConnection() == null) {
            return 1;
        }
        if (applyDropHeld(mc.player, mc.gameMode, entireByte == 1)) {
            out[0] = 1;
        }
        return 1;
    }

    /** Called once per client tick on the render thread to refresh open creative-tab icons, drain deferred stops, and stop voices on pause. */
    static void onClientTick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        Mc264FrameReadback.onClientTick(mc);
        Mc264HeldCanvas.onClientTick(mc);
        long curEpoch = Mc264CreativeVariants.overrideEpoch();
        if (curEpoch != lastCreativeOverrideEpoch) {
            lastCreativeOverrideEpoch = curEpoch;
            if (mc.gui != null && mc.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen cs) {
                CreativeTabPages.rebuildForVariantChange(cs);
            }
        }
        if (!hasAnyVoices && PENDING_STOP.isEmpty()) {
            return;
        }
        SoundManager sm = mc.getSoundManager();
        if (sm == null) {
            return;
        }
        drainPendingStops(sm);
        if (hasAnyVoices) {
            tickVoices(mc.isPaused(), sinkFor(sm));
        }
    }

    /** Stops looping and 3D voices while paused, and prunes stopped/inactive voices. */
    static void tickVoices(boolean paused, VoiceSink sink) {
        if (!hasAnyVoices || sink == null) {
            return;
        }
        ArrayList<ModClientVoice> toStop = null;
        synchronized (LOCK) {
            Iterator<Map.Entry<Integer, HashMap<Long, ModClientVoice>>> sit = BY_SLOT.entrySet().iterator();
            while (sit.hasNext()) {
                HashMap<Long, ModClientVoice> map = sit.next().getValue();
                Iterator<Map.Entry<Long, ModClientVoice>> vit = map.entrySet().iterator();
                while (vit.hasNext()) {
                    ModClientVoice v = vit.next().getValue();
                    if (v.isStopped() || !sink.isActive(v)) {
                        vit.remove();
                    } else if (paused && (v.isLooping || !v.isUi2d)) {
                        vit.remove();
                        if (toStop == null) {
                            toStop = new ArrayList<>();
                        }
                        toStop.add(v);
                    }
                }
                if (map.isEmpty()) {
                    sit.remove();
                }
            }
            hasAnyVoices = !BY_SLOT.isEmpty();
        }
        if (toStop != null) {
            for (ModClientVoice v : toStop) {
                v.requestStop();
                sink.stop(v);
            }
        }
    }

    private static List<ModClientVoice> removeAllForSlot(int modSlot) {
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.remove(Integer.valueOf(modSlot));
            hasAnyVoices = !BY_SLOT.isEmpty();
            if (map == null || map.isEmpty()) {
                return List.of();
            }
            return new ArrayList<>(map.values());
        }
    }

    private static void drainPendingStops(SoundManager sm) {
        ModClientVoice v;
        while ((v = PENDING_STOP.poll()) != null) {
            v.requestStop();
            sm.stop(v);
        }
    }

    private static void stopOrQueue(List<ModClientVoice> voices) {
        if (voices.isEmpty()) {
            return;
        }
        for (ModClientVoice v : voices) {
            v.requestStop();
        }
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            // Unit-test JVM without an initialized Minecraft singleton.
        }
        if (mc != null && mc.isSameThread() && mc.getSoundManager() != null) {
            SoundManager sm = mc.getSoundManager();
            for (ModClientVoice v : voices) {
                sm.stop(v);
            }
        } else {
            PENDING_STOP.addAll(voices);
        }
    }

    /** Thread-safely stops all voices owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (!hasAnyVoices) {
            return;
        }
        stopOrQueue(removeAllForSlot(modSlot));
    }

    /** Stops all active client voices across all slots (world swap, disconnect, or shutdown). */
    private static final java.util.concurrent.atomic.AtomicLong LAST_NARRATE_NS = new java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE);

    static void resetNarrateRateLimit() {
        LAST_NARRATE_NS.set(Long.MIN_VALUE);
    }

    static boolean tryAcquireNarrateSlot(long nowNs) {
        while (true) {
            long prev = LAST_NARRATE_NS.get();
            if (prev != Long.MIN_VALUE && nowNs - prev < ClientMediaCodec.NARRATE_MIN_INTERVAL_NS) {
                return false;
            }
            if (LAST_NARRATE_NS.compareAndSet(prev, nowNs)) {
                return true;
            }
        }
    }

    static boolean isValidNarrateText(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len <= 0 || len > ClientMediaCodec.NARRATE_MAX_BYTES || off > buf.length - len) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            int b = buf[off + i] & 0xFF;
            if (b < 0x20 || b == 0x7F) return false;
        }
        try {
            java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            dec.decode(java.nio.ByteBuffer.wrap(buf, off, len));
            return true;
        } catch (java.nio.charset.CharacterCodingException e) {
            return false;
        }
    }

    private static int syncNarrate(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 5 || inLen > 4 + ClientMediaCodec.NARRATE_MAX_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int intr = in[0] & 0xFF;
        int tlen = (in[2] & 0xFF) | ((in[3] & 0xFF) << 8);
        if (intr > 1 || in[1] != 0 || 4 + tlen != inLen || !isValidNarrateText(in, 4, tlen)) {
            return -1;
        }
        out[0] = 0;
        if (ad.hostRuntime().isHeadless() || Boolean.getBoolean("marrow.headless") || mc == null || !mc.isSameThread()) {
            return 1;
        }
        if (mc.options == null || mc.options.narrator() == null) return 1;
        net.minecraft.client.NarratorStatus status = mc.options.narrator().get();
        if (status == null || !status.shouldNarrateSystem()) return 1;
        net.minecraft.client.GameNarrator narrator = mc.getNarrator();
        if (narrator == null || !narrator.isActive()) return 1;
        if (!tryAcquireNarrateSlot(System.nanoTime())) return 1;
        String msg = new String(in, 4, tlen, java.nio.charset.StandardCharsets.UTF_8);
        if (intr == 1) {
            narrator.saySystemNow(msg);
        } else {
            narrator.saySystemQueued(net.minecraft.network.chat.Component.literal(msg));
        }
        out[0] = 1;
        return 1;
    }

    static void reset() {
        resetNarrateRateLimit();
        Mc264FrameReadback.reset();
        Mc264HeldCanvas.reset();
        Mc264ItemDisplay.resetPotionColors();
        ArrayList<ModClientVoice> all = new ArrayList<>();
        synchronized (LOCK) {
            for (HashMap<Long, ModClientVoice> map : BY_SLOT.values()) {
                all.addAll(map.values());
            }
            BY_SLOT.clear();
            hasAnyVoices = false;
        }
        stopOrQueue(all);
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            // Unit-test JVM without Minecraft.
        }
        if (mc != null && mc.isSameThread() && mc.getSoundManager() != null) {
            drainPendingStops(mc.getSoundManager());
        } else if (mc == null) {
            PENDING_STOP.clear();
        }
    }

    /** Returns the number of tracked voices for {@code modSlot} (for tests). */
    static int activeCountForSlot(int modSlot) {
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
            return map != null ? map.size() : 0;
        }
    }

    /** Returns the number of deferred off-thread stop entries (for tests). */
    static int pendingStopCount() {
        return PENDING_STOP.size();
    }
}
