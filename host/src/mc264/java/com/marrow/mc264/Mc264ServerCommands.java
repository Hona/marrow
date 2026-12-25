package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-safe {@code /marrow} command router invoked from {@link Mc264Adapter#onCommand}
 * ({@code Commands.performCommand} head-veto). Contains zero {@code net.minecraft.client.*}
 * references so it loads cleanly on dedicated servers.
 *
 * <p>Permission policy:
 * <ul>
 *   <li>Unpublished singleplayer owner ({@code !dedicated && !published && isSingleplayerOwner})
 *       is allowed for all subcommands, including when cheats are off.</li>
 *   <li>Server console ({@code !isPlayer && !hasEntity && permissionLevel >= 4}, including
 *       {@code POST /act {"type":"cmd"}}) is allowed for all subcommands (except {@code catchup}
 *       on dedicated/published servers).</li>
 *   <li>Command blocks, command-block minecarts, datapack functions, and non-player entities
 *       ({@code !isPlayer && (permissionLevel < 4 || hasEntity)}) are rejected.</li>
 *   <li>Player operators require {@code permissionLevel >= 2} ({@code >= 3} for
 *       {@code config reload} / {@code reload-config} and {@code xray allow_all} on dedicated
 *       servers).</li>
 * </ul>
 */
public final class Mc264ServerCommands {
    /** Maximum offline catch-up / fast-forward / forecast ticks accepted per command (8 h at 20 TPS). */
    public static final long MAX_SIM_TICKS = 576_000L;
    /** Default wall-clock budget for {@code /marrow forecast} in milliseconds. */
    public static final long DEFAULT_FORECAST_MAX_MS = 2_000L;
    /** Default wall-clock budget for {@code /marrow ff} and {@code /marrow catchup} in milliseconds. */
    public static final long DEFAULT_FF_MAX_MS = 30_000L;
    /** Default per-tick slice budget for {@code /marrow ff} and {@code /marrow catchup} in milliseconds. */
    public static final long DEFAULT_SLICE_MS = 25L;

    /**
     * Optional integration hook so server config-sync can reload local {@code .bcfg} files and
     * broadcast an {@code MCS1} delta in one step. Defaults to {@code marrow.ctl.cfg.reload_local}.
     */
    @FunctionalInterface
    public interface ConfigReloadHook {
        /** Reloads server-side mod configs and returns the reloaded file count, or {@code < 0} on error. */
        int reloadAndBroadcast(MinecraftServer server, HostCoreRuntime runtime);
    }

    /**
     * Optional integration hook so the timeline sidecar can capture and restore player inventory,
     * {@code MarrowBlock} deltas, and vanilla container state alongside native {@code WorldSaveBlobs},
     * and coordinate fast-forward, catch-up, forecast, and cancel jobs. Defaults to the active
     * {@link Mc264Adapter}'s {@link Mc264TimelineSidecar} (singleplayer-gated), falling back to raw
     * {@code marrow.ctl.sim.*} controls only when no adapter is active.
     */
    public interface TimelineSidecarHook {
        /** Captures a synchronized snapshot and returns {@code snapshot_id >= 1}, or {@code < 0} on error. */
        int snapshot(MinecraftServer server, HostCoreRuntime runtime, String label, long unixMs);

        /** Restores snapshot {@code id} ({@code 0} = latest) and returns {@code >= 1}, or {@code < 0} on error. */
        int rewind(MinecraftServer server, HostCoreRuntime runtime, long id);

        /**
         * Optional detailed rewind returning {@link Mc264TimelineSidecar.RewindResult} so failure
         * reasons and skipped unloaded counts are surfaced. Returning {@code null} falls back to
         * {@link #rewind}.
         */
        default Mc264TimelineSidecar.RewindResult rewindDetailed(
            MinecraftServer server,
            HostCoreRuntime runtime,
            long id
        ) {
            return null;
        }

        /** Starts a time-sliced fast-forward or catch-up job and returns {@code 0} on success. */
        default int startFastForward(
            MinecraftServer server,
            HostCoreRuntime runtime,
            long ticks,
            long maxMs,
            boolean exact,
            String reason
        ) {
            return runtime.setControl(HostCoreRuntime.CTL_SIM_START_FF, buildStartFfJson(ticks, maxMs, exact, reason));
        }

        /** Runs a synchronous non-mutating forecast and returns {@code 0} on success. */
        default int runForecast(
            MinecraftServer server,
            HostCoreRuntime runtime,
            long ticks,
            long maxMs,
            boolean exact
        ) {
            return runtime.setControl(HostCoreRuntime.CTL_SIM_RUN_FORECAST, buildForecastJson(ticks, maxMs, exact));
        }

        /** Cancels an active fast-forward job and schedules any coalesced commands to flush. */
        default int cancelFastForward(MinecraftServer server, HostCoreRuntime runtime) {
            return runtime.setControl(HostCoreRuntime.CTL_SIM_CANCEL_FF, "");
        }
    }

    /** Pure, testable description of a {@link CommandSourceStack}'s privilege and origin. */
    public record SourceGate(
        boolean isPlayer,
        boolean hasEntity,
        int permissionLevel,
        boolean dedicatedServer,
        boolean published,
        boolean singleplayerOwner
    ) {
        /** Returns {@code true} for the server console ({@code !isPlayer && !hasEntity && level >= 4}). */
        public boolean isConsole() {
            return !isPlayer && !hasEntity && permissionLevel >= 4;
        }

        /** Returns {@code true} for the owner of an unpublished singleplayer world. */
        public boolean isLocalOwner() {
            return isPlayer && !dedicatedServer && !published && singleplayerOwner;
        }

        /** Returns {@code true} when running in an unpublished singleplayer world. */
        public boolean isUnpublishedSingleplayer() {
            return !dedicatedServer && !published;
        }
    }

    /** Outcome returned by {@link #checkAccess(SourceGate, String, String)} and {@link #dispatch}. */
    public record CommandReply(boolean ok, String message) {}

    /** Minimal runtime sink used by {@link #dispatch} for zero-Bootstrap unit testing. */
    interface RuntimeOps {
        boolean isInitialized();
        int setControl(String key, String value);
        int setConfig(String key, String value);
        byte[] queryBytes(long kind, long arg);
        int reloadConfig();
        int snapshot(String label, long unixMs);
        int rewind(long id);
        default CommandReply rewindReply(long id) {
            int rc = rewind(id);
            return rc >= 1
                ? new CommandReply(true, "Rewound to snapshot #" + rc + ".")
                : new CommandReply(false, "Rewind failed (rc=" + rc + ").");
        }
        default int startFastForward(long ticks, long maxMs, boolean exact, String reason) {
            return setControl(HostCoreRuntime.CTL_SIM_START_FF, buildStartFfJson(ticks, maxMs, exact, reason));
        }
        default int runForecast(long ticks, long maxMs, boolean exact) {
            return setControl(HostCoreRuntime.CTL_SIM_RUN_FORECAST, buildForecastJson(ticks, maxMs, exact));
        }
        default int cancelFastForward() {
            return setControl(HostCoreRuntime.CTL_SIM_CANCEL_FF, "");
        }
        long nowMillis();
    }

    private static volatile ConfigReloadHook configReloadHook;
    private static volatile TimelineSidecarHook timelineSidecarHook;

    private Mc264ServerCommands() {}

    /** Installs (or clears with {@code null}) the server config reload-and-broadcast hook. */
    public static void setConfigReloadHook(ConfigReloadHook hook) {
        configReloadHook = hook;
    }

    /** Installs (or clears with {@code null}) the timeline sidecar snapshot/rewind hook. */
    public static void setTimelineSidecarHook(TimelineSidecarHook hook) {
        timelineSidecarHook = hook;
    }

    private static TimelineSidecarHook resolveTimelineHook() {
        TimelineSidecarHook hook = timelineSidecarHook;
        if (hook != null) {
            return hook;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad != null) {
            return defaultSidecarHook(ad.timelineSidecar, ad.timelineHooks);
        }
        return null;
    }

    /** Builds the default {@link TimelineSidecarHook} backed by {@link Mc264TimelineSidecar}. */
    static TimelineSidecarHook defaultSidecarHook(
        Mc264TimelineSidecar sidecar,
        Mc264TimelineSidecar.WorldHooks hooks
    ) {
        return new TimelineSidecarHook() {
            @Override
            public int snapshot(MinecraftServer server, HostCoreRuntime runtime, String label, long unixMs) {
                long id = sidecar.takeSnapshot(server, runtime, hooks, label, unixMs);
                if (id >= 1L && id <= Integer.MAX_VALUE) {
                    return (int) id;
                }
                return id < 0L ? (int) id : -2;
            }

            @Override
            public int rewind(MinecraftServer server, HostCoreRuntime runtime, long id) {
                return rewindResultToRc(sidecar.rewindToSnapshot(server, runtime, hooks, id));
            }

            @Override
            public Mc264TimelineSidecar.RewindResult rewindDetailed(
                MinecraftServer server,
                HostCoreRuntime runtime,
                long id
            ) {
                return sidecar.rewindToSnapshot(server, runtime, hooks, id);
            }

            @Override
            public int startFastForward(
                MinecraftServer server,
                HostCoreRuntime runtime,
                long ticks,
                long maxMs,
                boolean exact,
                String reason
            ) {
                return sidecar.startFastForward(server, runtime, ticks, maxMs, exact, reason);
            }

            @Override
            public int runForecast(
                MinecraftServer server,
                HostCoreRuntime runtime,
                long ticks,
                long maxMs,
                boolean exact
            ) {
                return sidecar.runForecast(server, runtime, ticks, maxMs, exact);
            }

            @Override
            public int cancelFastForward(MinecraftServer server, HostCoreRuntime runtime) {
                if (!Mc264TimelineSidecar.isSingleplayerAllowed(server)) {
                    return -3;
                }
                return sidecar.cancelFastForward(runtime);
            }
        };
    }

    static int rewindResultToRc(Mc264TimelineSidecar.RewindResult res) {
        if (res == null) {
            return -2;
        }
        if (res.status() == Mc264TimelineSidecar.RewindStatus.OK
            && res.snapshotId() >= 1L && res.snapshotId() <= Integer.MAX_VALUE) {
            return (int) res.snapshotId();
        }
        return res.nativeRc() < 0 ? res.nativeRc() : -2;
    }

    static CommandReply formatRewindReply(Mc264TimelineSidecar.RewindResult res) {
        if (res == null) {
            return new CommandReply(false, "Rewind failed (rc=-2).");
        }
        if (res.status() != Mc264TimelineSidecar.RewindStatus.OK) {
            return new CommandReply(false, Mc264TimelineSidecar.formatRewindFailure(res));
        }
        if (res.blocksSkippedUnloaded() > 0 || res.containersSkippedUnloaded() > 0) {
            return new CommandReply(
                true,
                "Rewound to snapshot #" + res.snapshotId()
                    + " (skipped " + res.blocksSkippedUnloaded() + " unloaded block(s), "
                    + res.containersSkippedUnloaded() + " unloaded container(s))."
            );
        }
        return new CommandReply(true, "Rewound to snapshot #" + res.snapshotId() + ".");
    }

    /**
     * Returns {@code true} when {@code rawCommand} (already stripped of the single command-prefix
     * {@code '/'} by {@code Commands.performPrefixedCommand} / {@code sendCommand}) targets the
     * {@code marrow} root literal. Never strips a leading {@code '/'} so {@code //marrow} cannot
     * bypass client-side {@code Ui.send_chat} suppression.
     */
    public static boolean isMarrowCommand(String rawCommand) {
        if (rawCommand == null || rawCommand.length() < 6) {
            return false;
        }
        if (!rawCommand.regionMatches(0, "marrow", 0, 6)) {
            return false;
        }
        return rawCommand.length() == 6 || rawCommand.charAt(6) == ' ';
    }

    /**
     * Evaluates whether {@code gate} may run {@code /marrow <sub> [arg0]}.
     * Returns {@code null} when permitted, or a concise denial reason when rejected.
     */
    public static String checkAccess(SourceGate gate, String sub, String arg0) {
        if (gate == null) {
            return "Command source is unavailable.";
        }
        // Reject command blocks, datapack functions (level < 4), and non-player entities.
        if (!gate.isPlayer() && !gate.isConsole()) {
            return "Command blocks and non-player sources cannot run /marrow commands.";
        }
        boolean isCatchup = "catchup".equals(sub);
        if (isCatchup && !gate.isUnpublishedSingleplayer()) {
            return "/marrow catchup is only available in unpublished singleplayer.";
        }
        if (gate.isLocalOwner() || gate.isConsole()) {
            return null;
        }
        boolean isAdminSub = "reload-config".equals(sub)
            || ("config".equals(sub) && "reload".equals(arg0))
            || ("xray".equals(sub) && "allow_all".equals(arg0));
        int required = (isAdminSub && gate.dedicatedServer()) ? 3 : 2;
        if (gate.permissionLevel() < required) {
            return "Requires operator permission level " + required + " or higher.";
        }
        return null;
    }

    /**
     * Intercepts {@code /marrow ...} from {@link Mc264Adapter#onCommand}.
     * Returns {@code true} when consumed (including on permission denial or bad syntax),
     * or {@code false} for all other commands.
     */
    public static boolean handleServerCommand(HostCoreRuntime runtime, CommandSourceStack source, String command) {
        if (runtime == null || !isMarrowCommand(command)) {
            return false;
        }
        if (source == null) {
            return true;
        }
        MinecraftServer srv = source.getServer();
        if (srv == null) {
            source.sendFailure(Component.literal("[Marrow] Server is unavailable."));
            return true;
        }
        boolean dedicated = runtime.isDedicatedServer() || srv.isDedicatedServer();
        boolean published = srv.isPublished();
        ServerPlayer sp = source.getPlayer();
        boolean isPlayer = source.isPlayer() && sp != null;
        boolean hasEntity = source.getEntity() != null;
        boolean spOwner = isPlayer && !dedicated && !published
            && srv.isSingleplayerOwner(sp.nameAndId());
        int perm = Mc264Adapter.permissionLevel(source);
        SourceGate gate = new SourceGate(isPlayer, hasEntity, perm, dedicated, published, spOwner);

        RuntimeOps ops = new RuntimeOps() {
            @Override
            public boolean isInitialized() {
                return runtime.isInitialized() && !runtime.isShutdown();
            }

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
            public int reloadConfig() {
                ConfigReloadHook hook = configReloadHook;
                if (hook != null) {
                    return hook.reloadAndBroadcast(srv, runtime);
                }
                if (Mc264Adapter.active() != null) {
                    return MarrowServerConfigSync.reloadAndBroadcast(srv).localReloadedFiles();
                }
                return runtime.setControl(HostCoreRuntime.CTL_CFG_RELOAD_LOCAL, "");
            }

            @Override
            public int snapshot(String label, long unixMs) {
                TimelineSidecarHook hook = resolveTimelineHook();
                if (hook != null) {
                    return hook.snapshot(srv, runtime, label, unixMs);
                }
                JsonObject obj = new JsonObject();
                obj.addProperty("label", label);
                obj.addProperty("unix_ms", unixMs);
                return runtime.setControl(HostCoreRuntime.CTL_SIM_SNAPSHOT, obj.toString());
            }

            @Override
            public int rewind(long id) {
                TimelineSidecarHook hook = resolveTimelineHook();
                if (hook != null) {
                    return hook.rewind(srv, runtime, id);
                }
                JsonObject obj = new JsonObject();
                obj.addProperty("id", id);
                return runtime.setControl(HostCoreRuntime.CTL_SIM_RESTORE, obj.toString());
            }

            @Override
            public CommandReply rewindReply(long id) {
                TimelineSidecarHook hook = resolveTimelineHook();
                if (hook != null) {
                    Mc264TimelineSidecar.RewindResult res = hook.rewindDetailed(srv, runtime, id);
                    if (res != null) {
                        return formatRewindReply(res);
                    }
                }
                return RuntimeOps.super.rewindReply(id);
            }

            @Override
            public int startFastForward(long ticks, long maxMs, boolean exact, String reason) {
                TimelineSidecarHook hook = resolveTimelineHook();
                if (hook != null) {
                    return hook.startFastForward(srv, runtime, ticks, maxMs, exact, reason);
                }
                return RuntimeOps.super.startFastForward(ticks, maxMs, exact, reason);
            }

            @Override
            public int runForecast(long ticks, long maxMs, boolean exact) {
                TimelineSidecarHook hook = resolveTimelineHook();
                if (hook != null) {
                    return hook.runForecast(srv, runtime, ticks, maxMs, exact);
                }
                return RuntimeOps.super.runForecast(ticks, maxMs, exact);
            }

            @Override
            public int cancelFastForward() {
                TimelineSidecarHook hook = resolveTimelineHook();
                if (hook != null) {
                    return hook.cancelFastForward(srv, runtime);
                }
                return RuntimeOps.super.cancelFastForward();
            }

            @Override
            public long nowMillis() {
                return System.currentTimeMillis();
            }
        };

        List<CommandReply> replies = dispatch(ops, gate, command);
        for (CommandReply r : replies) {
            Component msg = Component.literal("[Marrow] " + r.message());
            if (r.ok()) {
                source.sendSuccess(() -> msg, false);
            } else {
                source.sendFailure(msg);
            }
        }
        return true;
    }

    /** Pure command dispatcher used by {@link #handleServerCommand} and {@code Mc264CommandsTest}. */
    static List<CommandReply> dispatch(RuntimeOps ops, SourceGate gate, String rawCommand) {
        if (!isMarrowCommand(rawCommand)) {
            return List.of(new CommandReply(false, "Unknown command."));
        }
        String rest = rawCommand.length() > 6 ? rawCommand.substring(6).trim() : "";
        if (hasControlChars(rest)) {
            return List.of(new CommandReply(false, "Rejected command containing control characters."));
        }
        String[] headTail = splitFirst(rest);
        String sub = headTail[0].toLowerCase(Locale.ROOT);
        String tail = headTail[1];
        String[] argSplit = splitFirst(tail);
        String arg0 = argSplit[0].toLowerCase(Locale.ROOT);

        String denied = checkAccess(gate, sub, arg0);
        if (denied != null) {
            return List.of(new CommandReply(false, denied));
        }
        if (!ops.isInitialized()) {
            return List.of(new CommandReply(false, "Marrow runtime is not initialized."));
        }

        return switch (sub) {
            case "", "help" -> List.of(new CommandReply(true,
                "/marrow <status|pack|xray|timeline|snapshot [label]|snapshots|rewind <id|latest|label>|"
                    + "forecast <ticks> [max_ms] [--exact]|ff <ticks> [max_ms] [--exact]|"
                    + "catchup [ticks|preview|skip]|quarantine <mod>|unquarantine <mod>|config reload|reload-config>"));
            case "status" -> handleStatus(ops);
            case "pack" -> handlePack(ops);
            case "xray" -> handleXray(ops, tail);
            case "timeline" -> handleTimeline(ops, gate);
            case "snapshot", "snap" -> handleSnapshot(ops, tail);
            case "snapshots", "snaps" -> handleSnapshots(ops);
            case "rewind" -> handleRewind(ops, tail);
            case "forecast" -> handleForecast(ops, tail);
            case "fastforward", "ff" -> handleFastForward(ops, tail);
            case "catchup" -> handleCatchup(ops, tail);
            case "quarantine" -> handleQuarantine(ops, tail, true);
            case "unquarantine" -> handleQuarantine(ops, tail, false);
            case "reload-config" -> handleConfigReload(ops, tail);
            case "config" -> {
                if ("reload".equals(arg0) && argSplit[1].isEmpty()) {
                    yield handleConfigReload(ops, "");
                }
                yield List.of(new CommandReply(false, "Usage: /marrow config reload"));
            }
            default -> List.of(new CommandReply(false, "Unknown /marrow subcommand '" + sub + "'. Try /marrow help."));
        };
    }

    private static List<CommandReply> handleStatus(RuntimeOps ops) {
        JsonObject ps = queryJsonObject(ops, HostCoreRuntime.QUERY_PACK_SWAP_STATUS_JSON);
        int modCount = 0;
        byte[] ml = ops.queryBytes(HostAbi.QUERY_MOD_LIST_JSON, 0L);
        if (ml != null && ml.length > 0) {
            try {
                JsonElement el = JsonParser.parseString(new String(ml, StandardCharsets.UTF_8));
                if (el.isJsonArray()) {
                    modCount = el.getAsJsonArray().size();
                }
            } catch (RuntimeException ignored) {
                modCount = 0;
            }
        }
        JsonObject tl = queryJsonObject(ops, HostCoreRuntime.QUERY_TIMELINE_JSON);
        int snaps = 0;
        if (tl != null && tl.has("snapshots") && tl.get("snapshots").isJsonArray()) {
            snaps = tl.getAsJsonArray("snapshots").size();
        }
        long epoch = jsonLong(ps, "pack_epoch", 0L);
        long active = jsonLong(ps, "active_slots", 0L);
        long loaded = jsonLong(ps, "cdylibs_loaded", 0L);
        long cap = jsonLong(ps, "cdylibs_cap", 0L);
        boolean append = jsonBool(ps, "append_mode", false);
        return List.of(new CommandReply(true,
            "mods=" + modCount + " (active=" + active + "), epoch=" + epoch
                + ", append_mode=" + append + ", cdylibs=" + loaded + "/" + cap
                + ", snapshots=" + snaps));
    }

    private static List<CommandReply> handlePack(RuntimeOps ops) {
        JsonObject ps = queryJsonObject(ops, HostCoreRuntime.QUERY_PACK_SWAP_STATUS_JSON);
        if (ps == null) {
            return List.of(new CommandReply(false, "Pack status unavailable."));
        }
        List<CommandReply> out = new ArrayList<>();
        out.add(new CommandReply(true,
            "Pack: epoch=" + jsonLong(ps, "pack_epoch", 0L)
                + ", staging=" + jsonBool(ps, "staging", false)
                + ", append_mode=" + jsonBool(ps, "append_mode", false)
                + ", active_slots=" + jsonLong(ps, "active_slots", 0L)
                + ", cdylibs=" + jsonLong(ps, "cdylibs_loaded", 0L)
                + "/" + jsonLong(ps, "cdylibs_cap", 0L)));
        if (ps.has("revs") && ps.get("revs").isJsonArray()) {
            JsonArray revs = ps.getAsJsonArray("revs");
            for (JsonElement el : revs) {
                if (el.isJsonObject()) {
                    JsonObject r = el.getAsJsonObject();
                    out.add(new CommandReply(true,
                        "  " + jsonStr(r, "mod_id", "?")
                            + " r" + jsonLong(r, "current_rev", 0L)
                            + " (slot=" + jsonLong(r, "slot", -1L)
                            + ", clot_slot=" + jsonLong(r, "clot_slot", -1L) + ")"));
                }
            }
        }
        String err = jsonStr(ps, "last_error", "");
        if (!err.isEmpty()) {
            out.add(new CommandReply(false, "Last pack error: " + err));
        }
        return out;
    }

    private static List<CommandReply> handleXray(RuntimeOps ops, String tail) {
        String[] parts = splitFirst(tail);
        String arg = parts[0].isEmpty() ? "toggle" : parts[0].toLowerCase(Locale.ROOT);
        String rest = parts[1];
        if ("radius".equals(arg)) {
            Long r = parseUnsignedLong(rest);
            if (r == null || r < 8L || r > 128L) {
                return List.of(new CommandReply(false, "Usage: /marrow xray radius <8..128>"));
            }
            int rc = ops.setConfig("marrow.xray.radius", Long.toString(r));
            return rc >= 0
                ? List.of(new CommandReply(true, "X-Ray radius set to " + r + "."))
                : List.of(new CommandReply(false, "Failed to set X-Ray radius (rc=" + rc + ")."));
        }
        if ("allow_all".equals(arg)) {
            String v = "1".equals(rest) || "on".equalsIgnoreCase(rest) || "true".equalsIgnoreCase(rest) ? "1"
                : ("0".equals(rest) || "off".equalsIgnoreCase(rest) || "false".equalsIgnoreCase(rest) ? "0" : null);
            if (v == null) {
                return List.of(new CommandReply(false, "Usage: /marrow xray allow_all <on|off>"));
            }
            int rc = ops.setConfig("marrow.xray.allow_all", v);
            return rc >= 0
                ? List.of(new CommandReply(true, "X-Ray allow_all set to " + ("1".equals(v) ? "on" : "off") + "."))
                : List.of(new CommandReply(false, "Failed to set X-Ray allow_all (rc=" + rc + ")."));
        }
        if (!rest.isEmpty() || !isValidXrayMode(arg)) {
            return List.of(new CommandReply(false,
                "Usage: /marrow xray [on|off|toggle|cycle|all|item|fluid|energy|chemical|radius <8..128>|allow_all <on|off>]"));
        }
        int rc = ops.setConfig("marrow.xray", arg);
        return rc >= 0
            ? List.of(new CommandReply(true, "X-Ray: " + arg + "."))
            : List.of(new CommandReply(false, "Failed to update X-Ray (rc=" + rc + ")."));
    }

    static boolean isValidXrayMode(String arg) {
        return switch (arg) {
            case "0", "1", "on", "off", "toggle", "cycle", "all", "item", "fluid", "energy", "chemical" -> true;
            default -> false;
        };
    }

    private static List<CommandReply> handleTimeline(RuntimeOps ops, SourceGate gate) {
        if (gate.isLocalOwner()) {
            int rc = ops.setControl(HostCoreRuntime.CTL_UI_OPEN_BUILTIN, "0xFF02");
            return rc == 0
                ? List.of(new CommandReply(true, "Opening Timeline screen."))
                : List.of(new CommandReply(false, "Failed to open Timeline screen (rc=" + rc + ")."));
        }
        JsonObject tl = queryJsonObject(ops, HostCoreRuntime.QUERY_TIMELINE_JSON);
        if (tl == null) {
            return List.of(new CommandReply(false, "Timeline status unavailable."));
        }
        int snaps = tl.has("snapshots") && tl.get("snapshots").isJsonArray()
            ? tl.getAsJsonArray("snapshots").size() : 0;
        boolean busy = tl.has("active_job") && !tl.get("active_job").isJsonNull();
        return List.of(new CommandReply(true,
            "Timeline: mode=" + jsonStr(tl, "catchup_mode", "off")
                + ", snapshots=" + snaps
                + ", bytes=" + jsonLong(tl, "total_bytes", 0L) + "/" + jsonLong(tl, "cap_bytes", 0L)
                + ", active_job=" + busy));
    }

    private static List<CommandReply> handleSnapshot(RuntimeOps ops, String label) {
        if (label.length() > 128) {
            return List.of(new CommandReply(false, "Snapshot label must be 128 characters or fewer."));
        }
        int rc = ops.snapshot(label, ops.nowMillis());
        if (rc >= 1) {
            String suffix = label.isEmpty() ? "" : " (" + label + ")";
            return List.of(new CommandReply(true, "Saved snapshot #" + rc + suffix + "."));
        }
        return List.of(new CommandReply(false, "Snapshot failed (rc=" + rc + ")."));
    }

    private static List<CommandReply> handleSnapshots(RuntimeOps ops) {
        JsonObject tl = queryJsonObject(ops, HostCoreRuntime.QUERY_TIMELINE_JSON);
        if (tl == null || !tl.has("snapshots") || !tl.get("snapshots").isJsonArray()) {
            return List.of(new CommandReply(true, "No snapshots saved."));
        }
        JsonArray arr = tl.getAsJsonArray("snapshots");
        if (arr.isEmpty()) {
            return List.of(new CommandReply(true, "No snapshots saved."));
        }
        List<CommandReply> out = new ArrayList<>();
        out.add(new CommandReply(true, "Snapshots (" + arr.size() + "):"));
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject s = el.getAsJsonObject();
            String lbl = jsonStr(s, "label", "");
            String tag = lbl.isEmpty() ? "" : " \"" + lbl + "\"";
            out.add(new CommandReply(true,
                "  #" + jsonLong(s, "id", 0L)
                    + " tick=" + jsonLong(s, "tick", 0L)
                    + " (" + jsonLong(s, "total_bytes", 0L) + " B)" + tag));
        }
        return out;
    }

    private static List<CommandReply> handleRewind(RuntimeOps ops, String tail) {
        if (tail.isEmpty()) {
            return List.of(new CommandReply(false, "Usage: /marrow rewind <id|latest|label>"));
        }
        long id;
        if ("latest".equalsIgnoreCase(tail)) {
            id = 0L;
        } else {
            Long parsed = parseUnsignedLong(tail);
            if (parsed != null && parsed > 0L) {
                id = parsed;
            } else {
                long byLabel = resolveSnapshotIdByLabel(ops, tail);
                if (byLabel <= 0L) {
                    return List.of(new CommandReply(false, "No snapshot found matching '" + tail + "'."));
                }
                id = byLabel;
            }
        }
        return List.of(ops.rewindReply(id));
    }

    /** Resolves an exact snapshot label to the most recent (highest-ID) matching snapshot, or {@code 0}. */
    private static long resolveSnapshotIdByLabel(RuntimeOps ops, String label) {
        JsonObject tl = queryJsonObject(ops, HostCoreRuntime.QUERY_TIMELINE_JSON);
        if (tl == null || !tl.has("snapshots") || !tl.get("snapshots").isJsonArray()) {
            return 0L;
        }
        long bestId = 0L;
        for (JsonElement el : tl.getAsJsonArray("snapshots")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject s = el.getAsJsonObject();
            if (label.equals(jsonStr(s, "label", ""))) {
                long sid = jsonLong(s, "id", 0L);
                if (sid > bestId) {
                    bestId = sid;
                }
            }
        }
        return bestId;
    }

    private record SimArgs(long ticks, long maxMs, boolean exact) {}

    private static SimArgs parseSimArgs(String tail, long defaultMaxMs) {
        if (tail.isEmpty()) {
            return null;
        }
        String[] toks = tail.split("\\s+");
        Long ticks = null;
        Long maxMs = null;
        boolean exact = false;
        for (String tok : toks) {
            if ("--exact".equals(tok)) {
                exact = true;
            } else if (ticks == null) {
                ticks = parseUnsignedLong(tok);
                if (ticks == null || ticks <= 0L || ticks > MAX_SIM_TICKS) {
                    return null;
                }
            } else if (maxMs == null) {
                maxMs = parseUnsignedLong(tok);
                if (maxMs == null || maxMs <= 0L || maxMs > 600_000L) {
                    return null;
                }
            } else {
                return null;
            }
        }
        if (ticks == null) {
            return null;
        }
        return new SimArgs(ticks, maxMs != null ? maxMs : defaultMaxMs, exact);
    }

    private static List<CommandReply> handleForecast(RuntimeOps ops, String tail) {
        SimArgs args = parseSimArgs(tail, DEFAULT_FORECAST_MAX_MS);
        if (args == null) {
            return List.of(new CommandReply(false, "Usage: /marrow forecast <1..576000> [max_ms] [--exact]"));
        }
        int rc = ops.runForecast(args.ticks(), args.maxMs(), args.exact());
        if (rc != 0) {
            return List.of(new CommandReply(false, "Forecast failed (rc=" + rc + ")."));
        }
        JsonObject tl = queryJsonObject(ops, HostCoreRuntime.QUERY_TIMELINE_JSON);
        if (tl != null && tl.has("last_receipt") && tl.get("last_receipt").isJsonObject()) {
            JsonObject r = tl.getAsJsonObject("last_receipt");
            return List.of(new CommandReply(true,
                "Forecast complete: ran " + jsonLong(r, "ticks_run", 0L)
                    + "/" + jsonLong(r, "ticks_requested", args.ticks())
                    + " ticks (exact=" + jsonBool(r, "exact", args.exact()) + ", rolled back cleanly)."));
        }
        return List.of(new CommandReply(true, "Forecast complete for " + args.ticks() + " ticks."));
    }

    private static List<CommandReply> handleFastForward(RuntimeOps ops, String tail) {
        if ("cancel".equalsIgnoreCase(tail)) {
            int rc = ops.cancelFastForward();
            return rc == 0
                ? List.of(new CommandReply(true, "Cancelled active fast-forward job."))
                : List.of(new CommandReply(false, "Cancel failed (rc=" + rc + ")."));
        }
        SimArgs args = parseSimArgs(tail, DEFAULT_FF_MAX_MS);
        if (args == null) {
            return List.of(new CommandReply(false, "Usage: /marrow ff <1..576000|cancel> [max_ms] [--exact]"));
        }
        return startFastForward(ops, args.ticks(), args.maxMs(), args.exact(), "ff");
    }

    private static List<CommandReply> handleCatchup(RuntimeOps ops, String tail) {
        if ("skip".equalsIgnoreCase(tail)) {
            int rc = ops.setControl(HostCoreRuntime.CTL_SIM_SKIP_CATCHUP, Long.toString(ops.nowMillis()));
            return rc == 0
                ? List.of(new CommandReply(true, "Skipped pending offline catch-up."))
                : List.of(new CommandReply(false, "Skip catch-up failed (rc=" + rc + ")."));
        }
        if ("preview".equalsIgnoreCase(tail) || tail.isEmpty()) {
            long pendingTicks = Math.min(readPendingCatchupTicks(ops), MAX_SIM_TICKS);
            if (pendingTicks <= 0L) {
                return List.of(new CommandReply(false, "No pending offline catch-up. Pass /marrow catchup <ticks>."));
            }
            if ("preview".equalsIgnoreCase(tail)) {
                return handleForecast(ops, Long.toString(pendingTicks));
            }
            return startFastForward(ops, pendingTicks, DEFAULT_FF_MAX_MS, false, "catchup");
        }
        Long ticks = parseUnsignedLong(tail);
        if (ticks == null || ticks <= 0L || ticks > MAX_SIM_TICKS) {
            return List.of(new CommandReply(false, "Usage: /marrow catchup [1..576000|preview|skip]"));
        }
        return startFastForward(ops, ticks, DEFAULT_FF_MAX_MS, false, "catchup");
    }

    private static long readPendingCatchupTicks(RuntimeOps ops) {
        JsonObject tl = queryJsonObject(ops, HostCoreRuntime.QUERY_TIMELINE_JSON);
        if (tl == null || !tl.has("pending_catchup") || !tl.get("pending_catchup").isJsonObject()) {
            return 0L;
        }
        return jsonLong(tl.getAsJsonObject("pending_catchup"), "ticks", 0L);
    }

    private static String buildForecastJson(long ticks, long maxMs, boolean exact) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ticks", ticks);
        obj.addProperty("max_ms", maxMs);
        obj.addProperty("exact", exact);
        return obj.toString();
    }

    private static String buildStartFfJson(long ticks, long maxMs, boolean exact, String reason) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ticks", ticks);
        obj.addProperty("max_ms", maxMs);
        obj.addProperty("slice_ms", DEFAULT_SLICE_MS);
        obj.addProperty("exact", exact);
        obj.addProperty("reason", reason);
        return obj.toString();
    }

    private static List<CommandReply> startFastForward(RuntimeOps ops, long ticks, long maxMs, boolean exact, String reason) {
        int rc = ops.startFastForward(ticks, maxMs, exact, reason);
        if (rc == 0) {
            return List.of(new CommandReply(true, "Started " + reason + " for " + ticks + " ticks (max " + maxMs + " ms)."));
        }
        if (rc == -1) {
            return List.of(new CommandReply(false, "A fast-forward job is already running."));
        }
        return List.of(new CommandReply(false, "Failed to start " + reason + " (rc=" + rc + ")."));
    }

    private static List<CommandReply> handleQuarantine(RuntimeOps ops, String modId, boolean set) {
        if (!isValidModId(modId)) {
            return List.of(new CommandReply(false, "Usage: /marrow " + (set ? "quarantine" : "unquarantine") + " <mod_id>"));
        }
        int rc = ops.setControl(HostCoreRuntime.CTL_MOD_QUARANTINE, (set ? "set:" : "clear:") + modId);
        if (rc == 0) {
            return List.of(new CommandReply(true, (set ? "Quarantined " : "Unquarantined ") + modId + "."));
        }
        if (rc == HostCoreRuntime.PACK_SWAP_ERR_NOT_FOUND) {
            return List.of(new CommandReply(false, "Mod '" + modId + "' is not loaded."));
        }
        return List.of(new CommandReply(false, "Failed to update quarantine for '" + modId + "' (rc=" + rc + ")."));
    }

    private static List<CommandReply> handleConfigReload(RuntimeOps ops, String tail) {
        if (!tail.isEmpty()) {
            return List.of(new CommandReply(false, "Usage: /marrow config reload"));
        }
        int rc = ops.reloadConfig();
        return rc >= 0
            ? List.of(new CommandReply(true, "Reloaded " + rc + " mod config file(s)."))
            : List.of(new CommandReply(false, "Config reload failed (rc=" + rc + ")."));
    }

    static boolean isValidModId(String s) {
        if (s == null || s.isEmpty() || s.length() > 64 || "marrow".equals(s)) {
            return false;
        }
        char c0 = s.charAt(0);
        if (!((c0 >= 'a' && c0 <= 'z') || (c0 >= '0' && c0 <= '9'))) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String[] splitFirst(String s) {
        int n = s.length();
        int i = 0;
        while (i < n && s.charAt(i) == ' ') {
            i++;
        }
        int start = i;
        while (i < n && s.charAt(i) != ' ') {
            i++;
        }
        String head = s.substring(start, i);
        while (i < n && s.charAt(i) == ' ') {
            i++;
        }
        return new String[] { head, s.substring(i).trim() };
    }

    private static Long parseUnsignedLong(String s) {
        if (s == null || s.isEmpty() || s.length() > 18) {
            return null;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static JsonObject queryJsonObject(RuntimeOps ops, long kind) {
        byte[] raw = ops.queryBytes(kind, 0L);
        if (raw == null || raw.length == 0) {
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long jsonLong(JsonObject obj, String key, long fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsLong();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static boolean jsonBool(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static String jsonStr(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsString();
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}