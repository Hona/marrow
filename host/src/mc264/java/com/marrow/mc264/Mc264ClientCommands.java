package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.function.ToIntBiFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionProviderCheck;

/**
 * Client-only {@code /mod} and {@code /marrow} command router, {@link SuggestionBox#fromPacket}
 * tab-completion injector, and {@link HostCoreRuntime#QUERY_CLIENT_NOTICE} ({@code 30}) chat
 * drainer.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on a
 * dedicated server.
 *
 * <p>{@code /mod} is strictly client-only and is <b>never</b> forwarded over the wire to a
 * server. {@code ClientPacketListener.sendUnattendedCommand} (book/sign/chat click events)
 * bypasses {@code sendCommand} and never reaches this router; furthermore, every injected
 * suggestion node carries {@link SuggestionBox#RESTRICTED_COMMAND_CHECK} so
 * {@code SuggestionBox.verifyCommand} flags unattended invocations as
 * {@code PERMISSIONS_REQUIRED}.
 */
public final class Mc264ClientCommands {
    private static final int MAX_NOTICES_PER_DRAIN = 64;
    private static final long MOD_ID_CACHE_TTL_NS = 1_000_000_000L;
    private static final Command<SuggestionContext> NOOP = ctx -> 0;

    private static volatile long cachedModIdsEpoch = -1L;
    private static volatile long cachedModIdsAtNs;
    private static volatile List<String> cachedModIds = List.of();

    /** Pure, testable snapshot of the client-side command origin and session gate. */
    public record ClientGateContext(
        boolean suppressed,
        boolean sameThread,
        boolean chatScreen,
        boolean devMode,
        boolean localServer,
        boolean hasSingleplayerServer,
        boolean serverPresent,
        boolean serverDedicated,
        boolean serverPublished
    ) {
        /** Returns {@code true} when local singleplayer dev mutations are permitted. */
        public boolean isLocalDevAllowed() {
            return devMode
                && localServer
                && hasSingleplayerServer
                && serverPresent
                && !serverDedicated
                && !serverPublished;
        }
    }

    /** Routing decision produced by {@link #evaluate(ClientGateContext, String)}. */
    public enum Action {
        /** Not a {@code /mod} or client-only {@code /marrow} command; pass through to vanilla/mods. */
        PASS_THROUGH,
        /** Forward {@code /marrow <server-sub>} to the server (do not consume on client). */
        FORWARD_TO_SERVER,
        /** Blocked and consumed locally (never sent to the server). */
        REJECT_LOCAL,
        /** Blocked silently from {@code Ui.send_chat} (logged to diagnostics, never sent to server). */
        REJECT_SUPPRESSED,
        /** Dispatch {@code payload} to {@code marrow.ctl.mod.cmd}. */
        MOD_CTL,
        /** Open built-in screen {@code payload} ({@code "0xFF01"} or {@code "0xFF02"}). */
        OPEN_BUILTIN,
        /** Apply local {@code /marrow xray} config ({@code payload} is the trimmed arg string). */
        XRAY_LOCAL
    }

    /** Result of {@link #evaluate(ClientGateContext, String)}. */
    public record Decision(Action action, String payload, String error) {
        /** Returns {@code true} when {@code onClientSendCommand} must veto the network send. */
        public boolean consume() {
            return action != Action.PASS_THROUGH && action != Action.FORWARD_TO_SERVER;
        }
    }

    private Mc264ClientCommands() {}

    /** Returns {@code true} when {@code mc} and {@code runtime} allow live local dev mutations. */
    public static boolean isLocalDevAllowed(Minecraft mc, HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isDevMode() || runtime.isDedicatedServer() || mc == null) {
            return false;
        }
        if (!mc.isLocalServer() || !mc.hasSingleplayerServer()) {
            return false;
        }
        IntegratedServer srv = mc.getSingleplayerServer();
        return srv != null && !srv.isDedicatedServer() && !srv.isPublished();
    }

    /** Returns {@code true} when {@code sub} is a read-only {@code /mod} subcommand. */
    public static boolean isReadOnlyModSubcommand(String sub) {
        return sub.isEmpty() || "list".equals(sub) || "status".equals(sub) || "help".equals(sub);
    }

    /**
     * Pure gate and routing evaluation for a command string without its leading {@code '/'}.
     */
    public static Decision evaluate(ClientGateContext gate, String command) {
        if (command == null || command.isEmpty()) {
            return new Decision(Action.PASS_THROUGH, "", "");
        }
        if (gate == null || gate.suppressed()) {
            // Defense in depth: strip all leading '/' so Ui.send_chat("//marrow ...") cannot bypass suppression.
            String stripped = stripLeadingSlashes(command);
            boolean supMod = matchesRoot(stripped, "mod");
            boolean supMarrow = !supMod && matchesRoot(stripped, "marrow");
            if (supMod || supMarrow) {
                return new Decision(Action.REJECT_SUPPRESSED, "",
                    "Blocked mod-synthesized /" + (supMod ? "mod" : "marrow") + " command.");
            }
            return new Decision(Action.PASS_THROUGH, "", "");
        }
        boolean isMod = matchesRoot(command, "mod");
        boolean isMarrow = !isMod && matchesRoot(command, "marrow");
        if (!isMod && !isMarrow) {
            return new Decision(Action.PASS_THROUGH, "", "");
        }
        if (!gate.sameThread()) {
            return new Decision(Action.REJECT_LOCAL, "", "Commands must be submitted from the client thread.");
        }
        if (!gate.chatScreen()) {
            return new Decision(Action.REJECT_LOCAL, "", "Commands must be typed directly in chat.");
        }

        if (isMod) {
            String rest = command.length() > 3 ? command.substring(3).trim() : "";
            String sub = firstWord(rest).toLowerCase(Locale.ROOT);
            if (!isReadOnlyModSubcommand(sub) && !gate.isLocalDevAllowed()) {
                return new Decision(Action.REJECT_LOCAL, "", localDevDenialReason(gate));
            }
            return new Decision(Action.MOD_CTL, rest, "");
        }

        // `/marrow ...`
        String rest = command.length() > 6 ? command.substring(6).trim() : "";
        String sub = firstWord(rest).toLowerCase(Locale.ROOT);
        if (sub.isEmpty()) {
            return new Decision(Action.OPEN_BUILTIN, "0xFF01", "");
        }
        if ("timeline".equals(sub)) {
            String after = afterFirstWord(rest);
            if (!after.isEmpty()) {
                return new Decision(Action.REJECT_LOCAL, "", "Usage: /marrow timeline");
            }
            return new Decision(Action.OPEN_BUILTIN, "0xFF02", "");
        }
        if ("xray".equals(sub)) {
            String after = afterFirstWord(rest);
            if ("allow_all".equalsIgnoreCase(firstWord(after))) {
                return new Decision(Action.FORWARD_TO_SERVER, rest, "");
            }
            return new Decision(Action.XRAY_LOCAL, after, "");
        }
        if ("status".equals(sub) && afterFirstWord(rest).isEmpty()) {
            return new Decision(Action.MOD_CTL, "status", "");
        }
        return new Decision(Action.FORWARD_TO_SERVER, rest, "");
    }

    private static String localDevDenialReason(ClientGateContext gate) {
        if (!gate.devMode()) {
            return "Live /mod changes require launching with -Dmarrow.dev=true.";
        }
        if (!gate.localServer() || !gate.hasSingleplayerServer() || !gate.serverPresent() || gate.serverDedicated()) {
            return "Live /mod changes are disabled on remote servers (only /mod, /mod list, and /mod status are allowed).";
        }
        if (gate.serverPublished()) {
            return "Live /mod changes are disabled while the singleplayer world is open to LAN.";
        }
        return "Live /mod changes require an unpublished local singleplayer world.";
    }

    /**
     * Intercepts {@code /mod} and client-only {@code /marrow} subcommands from
     * {@link Mc264Adapter#onClientSendCommand(String)}. Returns {@code true} when consumed so
     * the command is never signed or sent to the server.
     */
    public static boolean handleClientSendCommand(Mc264Adapter adapter, Minecraft mc, String command) {
        if (adapter == null || command == null || command.isEmpty()) {
            return false;
        }
        HostCoreRuntime runtime = adapter.runtime();
        boolean suppressed = runtime.isClientCommandSuppressed();
        String probe = suppressed ? stripLeadingSlashes(command) : command;
        if (!matchesRoot(probe, "mod") && !matchesRoot(probe, "marrow")) {
            return false;
        }
        boolean sameThread = mc != null && mc.isSameThread();
        boolean chatScreen = sameThread && mc.gui != null && mc.gui.screen() instanceof ChatScreen;
        boolean localServer = mc != null && mc.isLocalServer();
        boolean hasSp = mc != null && mc.hasSingleplayerServer();
        IntegratedServer srv = hasSp ? mc.getSingleplayerServer() : null;
        ClientGateContext gate = new ClientGateContext(
            suppressed,
            sameThread,
            chatScreen,
            runtime.isDevMode(),
            localServer,
            hasSp,
            srv != null,
            srv != null && srv.isDedicatedServer(),
            srv != null && srv.isPublished()
        );
        Decision d = evaluate(gate, command);
        switch (d.action()) {
            case PASS_THROUGH, FORWARD_TO_SERVER -> {
                return false;
            }
            case REJECT_SUPPRESSED -> {
                runtime.diagnostics().warn("CLIENT_CMD_BLOCKED", d.error());
                return true;
            }
            case REJECT_LOCAL -> {
                if (sameThread) {
                    printLocal(mc, HostCoreRuntime.CLIENT_NOTICE_ERROR, d.error());
                } else {
                    runtime.diagnostics().warn("CLIENT_CMD_BLOCKED", d.error());
                }
                return true;
            }
            case MOD_CTL -> {
                if (!runtime.isInitialized()) {
                    printLocal(mc, HostCoreRuntime.CLIENT_NOTICE_ERROR, "Marrow runtime is not initialized yet.");
                    return true;
                }
                runtime.setControl(HostCoreRuntime.CTL_MOD_CMD, d.payload());
                drainClientNotices(mc, runtime);
                return true;
            }
            case OPEN_BUILTIN -> {
                if (!runtime.isInitialized()) {
                    printLocal(mc, HostCoreRuntime.CLIENT_NOTICE_ERROR, "Marrow runtime is not initialized yet.");
                    return true;
                }
                int rc = runtime.setControl(HostCoreRuntime.CTL_UI_OPEN_BUILTIN, d.payload());
                if (rc != 0) {
                    printLocal(mc, HostCoreRuntime.CLIENT_NOTICE_ERROR, "Could not open screen (rc=" + rc + ").");
                }
                return true;
            }
            case XRAY_LOCAL -> {
                applyLocalXray(adapter, mc, runtime, d.payload());
                return true;
            }
        }
        return false;
    }

    private static void applyLocalXray(Mc264Adapter adapter, Minecraft mc, HostCoreRuntime runtime, String argStr) {
        if (!runtime.isInitialized()) {
            printLocal(mc, HostCoreRuntime.CLIENT_NOTICE_ERROR, "Marrow runtime is not initialized yet.");
            return;
        }
        boolean isRemote = adapter.server() == null && mc != null && !mc.isLocalServer() && !mc.hasSingleplayerServer();
        Mc264ServerCommands.CommandReply reply = applyLocalXrayCore(
            argStr,
            runtime::setConfig,
            () -> {
                net.minecraft.network.Connection conn = null;
                if (isRemote) {
                    net.minecraft.client.multiplayer.ClientPacketListener cpl = mc.getConnection();
                    conn = cpl != null ? cpl.getConnection() : null;
                }
                adapter.xraySync.syncRemoteSubscription(runtime, isRemote, conn);
            }
        );
        printLocal(mc, reply.ok() ? HostCoreRuntime.CLIENT_NOTICE_OK : HostCoreRuntime.CLIENT_NOTICE_ERROR, reply.message());
    }

    /** Pure client-side {@code /marrow xray} handler (excluding server-forwarded {@code allow_all}). */
    static Mc264ServerCommands.CommandReply applyLocalXrayCore(
        String argStr,
        ToIntBiFunction<String, String> setConfig,
        Runnable onConfigChanged
    ) {
        String head = firstWord(argStr).toLowerCase(Locale.ROOT);
        String tail = afterFirstWord(argStr);
        if (head.isEmpty()) {
            head = "toggle";
        }
        if ("radius".equals(head)) {
            int radius;
            try {
                radius = Integer.parseInt(tail);
            } catch (NumberFormatException e) {
                return new Mc264ServerCommands.CommandReply(false, "Usage: /marrow xray radius <8..128>");
            }
            if (radius < 8 || radius > 128) {
                return new Mc264ServerCommands.CommandReply(false, "Usage: /marrow xray radius <8..128>");
            }
            int rc = setConfig.applyAsInt("marrow.xray.radius", Integer.toString(radius));
            if (rc >= 0) {
                if (onConfigChanged != null) {
                    onConfigChanged.run();
                }
                return new Mc264ServerCommands.CommandReply(true, "X-Ray radius set to " + radius + ".");
            }
            return new Mc264ServerCommands.CommandReply(false, "Failed to set X-Ray radius (rc=" + rc + ").");
        }
        if (!tail.isEmpty() || !Mc264ServerCommands.isValidXrayMode(head)) {
            return new Mc264ServerCommands.CommandReply(false,
                "Usage: /marrow xray [on|off|toggle|cycle|all|item|fluid|energy|chemical|radius <8..128>]");
        }
        int rc = setConfig.applyAsInt("marrow.xray", head);
        if (rc >= 0) {
            if (onConfigChanged != null) {
                onConfigChanged.run();
            }
            return new Mc264ServerCommands.CommandReply(true, "X-Ray: " + head + ".");
        }
        return new Mc264ServerCommands.CommandReply(false, "Failed to update X-Ray (rc=" + rc + ").");
    }

    /**
     * {@code AFTER_INVOKE} hook target inside {@link SuggestionBox#fromPacket} (immediately after
     * {@code new CommandDispatcher<>(root)}). Registers client-side {@code /mod} and
     * {@code /marrow} completion nodes with zero reflection and returns {@code dispatcher}.
     */
    public static CommandDispatcher<SuggestionContext> onSuggestionBoxDispatcher(
        CommandDispatcher<SuggestionContext> dispatcher
    ) {
        if (dispatcher == null) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || ad.runtime().isDedicatedServer()) {
            return dispatcher;
        }
        HostCoreRuntime runtime = ad.runtime();
        Minecraft mc = ad.clientInstance();
        boolean allowMutating = isLocalDevAllowed(mc, runtime);
        registerSuggestions(dispatcher, allowMutating, () -> queryCachedModIds(runtime));
        Mc264Brigadier.registerClientCommands(dispatcher, runtime.commandDefs(), runtime);
        return dispatcher;
    }

    /**
     * Registers {@code /mod} and {@code /marrow} completion trees onto {@code dispatcher}.
     * Every node uses {@link SuggestionBox#RESTRICTED_COMMAND_CHECK} (wrapped via
     * {@link Commands#hasPermission}) so {@code CommandBox.canNodeRun} always sees a
     * {@link PermissionProviderCheck} and {@code sendUnattendedCommand} cannot bypass
     * confirmation. Only unsigned Brigadier argument types are used.
     */
    public static void registerSuggestions(
        CommandDispatcher<SuggestionContext> dispatcher,
        boolean allowMutatingMod,
        Supplier<List<String>> modIdsSupplier
    ) {
        if (dispatcher == null) {
            return;
        }
        PermissionProviderCheck<SuggestionContext> restricted =
            Commands.hasPermission(SuggestionBox.RESTRICTED_COMMAND_CHECK);
        SuggestionProvider<SuggestionContext> modIds = (ctx, builder) -> {
            List<String> ids = modIdsSupplier != null ? modIdsSupplier.get() : List.of();
            String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String id : ids) {
                if (id != null && id.toLowerCase(Locale.ROOT).startsWith(rem)) {
                    builder.suggest(id);
                }
            }
            return builder.buildFuture();
        };

        LiteralArgumentBuilder<SuggestionContext> mod = lit("mod", restricted).executes(NOOP)
            .then(lit("list", restricted).executes(NOOP))
            .then(lit("status", restricted).executes(NOOP))
            .then(lit("help", restricted).executes(NOOP));
        if (allowMutatingMod) {
            mod.then(lit("allow", restricted).executes(NOOP)
                    .then(lit("on", restricted).executes(NOOP))
                    .then(lit("off", restricted).executes(NOOP)))
                .then(lit("new", restricted)
                    .then(arg("prompt", StringArgumentType.greedyString(), restricted).executes(NOOP)))
                .then(lit("edit", restricted)
                    .then(arg("id", StringArgumentType.word(), restricted).suggests(modIds)
                        .then(arg("prompt", StringArgumentType.greedyString(), restricted).executes(NOOP))))
                .then(lit("reload", restricted).executes(NOOP)
                    .then(arg("id", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)))
                .then(lit("load", restricted)
                    .then(arg("target", StringArgumentType.greedyString(), restricted).suggests(modIds).executes(NOOP)))
                .then(lit("disable", restricted)
                    .then(arg("id", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)))
                .then(lit("enable", restricted)
                    .then(arg("id", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)))
                .then(lit("rollback", restricted)
                    .then(arg("id", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)
                        .then(arg("rev", IntegerArgumentType.integer(1), restricted).executes(NOOP))))
                .then(lit("unload", restricted)
                    .then(arg("id", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)))
                .then(lit("cancel", restricted).executes(NOOP)
                    .then(arg("job_id", IntegerArgumentType.integer(1), restricted).executes(NOOP)));
        }
        dispatcher.register(mod);

        LiteralArgumentBuilder<SuggestionContext> xray = lit("xray", restricted).executes(NOOP);
        for (String mode : List.of("on", "off", "toggle", "cycle", "all", "item", "fluid", "energy", "chemical")) {
            xray.then(lit(mode, restricted).executes(NOOP));
        }
        xray.then(lit("radius", restricted)
            .then(arg("blocks", IntegerArgumentType.integer(8, 128), restricted).executes(NOOP)));
        xray.then(lit("allow_all", restricted)
            .then(lit("on", restricted).executes(NOOP))
            .then(lit("off", restricted).executes(NOOP)));

        LiteralArgumentBuilder<SuggestionContext> marrow = lit("marrow", restricted).executes(NOOP)
            .then(xray)
            .then(lit("timeline", restricted).executes(NOOP))
            .then(lit("status", restricted).executes(NOOP))
            .then(lit("pack", restricted).executes(NOOP))
            .then(lit("snapshot", restricted).executes(NOOP)
                .then(arg("label", StringArgumentType.greedyString(), restricted).executes(NOOP)))
            .then(lit("snap", restricted).executes(NOOP)
                .then(arg("label", StringArgumentType.greedyString(), restricted).executes(NOOP)))
            .then(lit("snapshots", restricted).executes(NOOP))
            .then(lit("snaps", restricted).executes(NOOP))
            .then(lit("rewind", restricted)
                .then(lit("latest", restricted).executes(NOOP))
                .then(arg("id", IntegerArgumentType.integer(1), restricted).executes(NOOP)))
            .then(simBranch("forecast", restricted, false))
            .then(simBranch("fastforward", restricted, true))
            .then(simBranch("ff", restricted, true))
            .then(lit("catchup", restricted).executes(NOOP)
                .then(lit("preview", restricted).executes(NOOP))
                .then(lit("skip", restricted).executes(NOOP))
                .then(arg("ticks", IntegerArgumentType.integer(1, (int) Mc264ServerCommands.MAX_SIM_TICKS), restricted).executes(NOOP)))
            .then(lit("quarantine", restricted)
                .then(arg("mod", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)))
            .then(lit("unquarantine", restricted)
                .then(arg("mod", StringArgumentType.word(), restricted).suggests(modIds).executes(NOOP)))
            .then(lit("config", restricted)
                .then(lit("reload", restricted).executes(NOOP)))
            .then(lit("reload-config", restricted).executes(NOOP));
        dispatcher.register(marrow);
    }

    private static LiteralArgumentBuilder<SuggestionContext> simBranch(
        String name,
        PermissionProviderCheck<SuggestionContext> req,
        boolean allowCancel
    ) {
        LiteralArgumentBuilder<SuggestionContext> b = lit(name, req)
            .then(arg("ticks", IntegerArgumentType.integer(1, (int) Mc264ServerCommands.MAX_SIM_TICKS), req).executes(NOOP)
                .then(lit("--exact", req).executes(NOOP))
                .then(arg("max_ms", IntegerArgumentType.integer(1, 600_000), req).executes(NOOP)
                    .then(lit("--exact", req).executes(NOOP))));
        if (allowCancel) {
            b.then(lit("cancel", req).executes(NOOP));
        }
        return b;
    }

    private static LiteralArgumentBuilder<SuggestionContext> lit(
        String name,
        PermissionProviderCheck<SuggestionContext> req
    ) {
        return LiteralArgumentBuilder.<SuggestionContext>literal(name).requires(req);
    }

    private static <T> RequiredArgumentBuilder<SuggestionContext, T> arg(
        String name,
        com.mojang.brigadier.arguments.ArgumentType<T> type,
        PermissionProviderCheck<SuggestionContext> req
    ) {
        return RequiredArgumentBuilder.<SuggestionContext, T>argument(name, type).requires(req);
    }

    /** Parses mod IDs from a {@link HostAbi#QUERY_MOD_LIST_JSON} payload. */
    static List<String> parseModIdsJson(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return List.of();
        }
        try {
            JsonElement el = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!el.isJsonArray()) {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (JsonElement item : el.getAsJsonArray()) {
                if (item.isJsonObject()) {
                    JsonObject obj = item.getAsJsonObject();
                    if (obj.has("id") && obj.get("id").isJsonPrimitive()) {
                        String id = obj.get("id").getAsString();
                        if (Mc264ServerCommands.isValidModId(id) && !out.contains(id)) {
                            out.add(id);
                        }
                    }
                }
            }
            return List.copyOf(out);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static List<String> queryCachedModIds(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized() || runtime.isShutdown()) {
            return List.of();
        }
        long epoch = runtime.packEpoch();
        long now = System.nanoTime();
        if (epoch == cachedModIdsEpoch && (now - cachedModIdsAtNs) < MOD_ID_CACHE_TTL_NS) {
            return cachedModIds;
        }
        List<String> ids = parseModIdsJson(runtime.queryBytes(HostAbi.QUERY_MOD_LIST_JSON, 0L));
        cachedModIds = ids;
        cachedModIdsEpoch = epoch;
        cachedModIdsAtNs = now;
        return ids;
    }

    /**
     * Drains up to 64 queued {@link HostCoreRuntime#QUERY_CLIENT_NOTICE} ({@code 30}) records
     * into {@code mc.gui.hud.getChat().addClientSystemMessage(...)} without broadcasting to any server.
     */
    public static void drainClientNotices(Minecraft mc, HostCoreRuntime runtime) {
        if (runtime == null || mc == null || mc.level == null || mc.player == null
            || mc.gui == null || mc.gui.hud == null) {
            return;
        }
        ChatComponent chat = mc.gui.hud.getChat();
        if (chat == null) {
            return;
        }
        for (int i = 0; i < MAX_NOTICES_PER_DRAIN; i++) {
            HostCoreRuntime.ClientNotice notice = runtime.pollClientNotice();
            if (notice == null) {
                return;
            }
            chat.addClientSystemMessage(formatNotice(notice.level(), notice.text()));
        }
    }

    /** Formats a severity-tagged local client chat line with a {@code [Marrow] } prefix. */
    public static Component formatNotice(int level, String text) {
        ChatFormatting prefixColor;
        ChatFormatting bodyColor;
        switch (level) {
            case HostCoreRuntime.CLIENT_NOTICE_WARN -> {
                prefixColor = ChatFormatting.GOLD;
                bodyColor = ChatFormatting.YELLOW;
            }
            case HostCoreRuntime.CLIENT_NOTICE_ERROR -> {
                prefixColor = ChatFormatting.RED;
                bodyColor = ChatFormatting.RED;
            }
            case HostCoreRuntime.CLIENT_NOTICE_OK -> {
                prefixColor = ChatFormatting.GREEN;
                bodyColor = ChatFormatting.WHITE;
            }
            default -> {
                prefixColor = ChatFormatting.GRAY;
                bodyColor = ChatFormatting.WHITE;
            }
        }
        return Component.literal("[Marrow] ").withStyle(prefixColor)
            .append(Component.literal(text == null ? "" : text).withStyle(bodyColor));
    }

    static void printLocal(Minecraft mc, int level, String text) {
        if (mc == null || mc.gui == null || mc.gui.hud == null) {
            return;
        }
        ChatComponent chat = mc.gui.hud.getChat();
        if (chat != null) {
            chat.addClientSystemMessage(formatNotice(level, text));
        }
    }

    private static String stripLeadingSlashes(String cmd) {
        int i = 0;
        int n = cmd.length();
        while (i < n && cmd.charAt(i) == '/') {
            i++;
        }
        return i == 0 ? cmd : cmd.substring(i);
    }

    private static boolean matchesRoot(String cmd, String root) {
        int rl = root.length();
        if (cmd.length() < rl || !cmd.regionMatches(0, root, 0, rl)) {
            return false;
        }
        return cmd.length() == rl || cmd.charAt(rl) == ' ';
    }

    private static String firstWord(String s) {
        int sp = s.indexOf(' ');
        return sp < 0 ? s : s.substring(0, sp);
    }

    private static String afterFirstWord(String s) {
        int sp = s.indexOf(' ');
        return sp < 0 ? "" : s.substring(sp + 1).trim();
    }
}