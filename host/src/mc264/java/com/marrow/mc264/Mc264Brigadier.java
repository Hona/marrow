package com.marrow.mc264;

import com.marrow.hostcore.CommandSuggestions;
import com.marrow.hostcore.CommandTreeCodec;
import com.marrow.hostcore.CommandTreeCodec.CommandDef;
import com.marrow.hostcore.CommandTreeCodec.NodeDef;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.FloatArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.LongArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.Permissions;

/**
 * Registers declarative {@code MCMD} v1 mod command trees into Minecraft {@code 26.4.1}'s
 * server {@link Commands} dispatcher and client {@link SuggestionBox} dispatcher.
 *
 * <p>Contains zero {@code net.minecraft.client.*} references so it verifies and runs cleanly on
 * both dedicated servers and clients. Uses {@code 26.4.1}'s {@code SerializableArgument} wrappers,
 * {@link Commands#hasPermission} ({@link PermissionProviderCheck}), and
 * {@link SuggestionProviders#serverOnly} so {@code SuggestionBox.fromFullTree} and
 * {@code ClientboundCommandsPacket} serialize every node without throwing.
 */
public final class Mc264Brigadier {
    private static final ThreadLocal<Boolean> IN_BRIGADIER_EXEC = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final Command<SuggestionContext> CLIENT_NOOP = ctx -> 0;
    private static volatile java.util.Set<String> registeredServerRoots = java.util.Set.of();

    private Mc264Brigadier() {}

    /** Tail hook on {@code Commands.registerVanillaCommands(CommandDispatcher, CommandSelection, CommandBuildContext)}. */
    public static void onRegisterServerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        if (dispatcher == null) return;
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null) return;
        List<CommandDef> defs = rt.commandDefs();
        registerServerCommands(dispatcher, defs, rt);
    }

    /** Registers all {@code SIDE_SERVER} definitions onto {@code dispatcher}, skipping conflicts. */
    public static int registerServerCommands(
        CommandDispatcher<CommandSourceStack> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt
    ) {
        return registerServerCommands(dispatcher, defs, rt, rt != null ? rt.commandSuggestions() : null);
    }

    static int registerServerCommands(
        CommandDispatcher<CommandSourceStack> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt,
        CommandSuggestions store
    ) {
        if (dispatcher == null || defs == null || defs.isEmpty()) {
            registeredServerRoots = java.util.Set.of();
            if (store != null) {
                store.setRegisteredRoots(CommandTreeCodec.SIDE_SERVER, Map.of());
            }
            return 0;
        }
        java.util.Set<String> roots = new java.util.LinkedHashSet<>();
        Map<String, String> rootOwners = new LinkedHashMap<>();
        int count = 0;
        for (CommandDef def : defs) {
            if (def.side() != CommandTreeCodec.SIDE_SERVER || def.nodes().isEmpty()) continue;
            String canonicalRoot = def.rootName();
            String ownerMod = def.ownerMod();
            List<String> names = new ArrayList<>(1 + def.aliases().size());
            names.add(canonicalRoot);
            names.addAll(def.aliases());
            List<List<Integer>> children = buildChildren(def.nodes());
            boolean registeredAny = false;
            for (String rootName : names) {
                if (!CommandTreeCodec.isValidToken(rootName) || CommandTreeCodec.isReservedRoot(rootName)) continue;
                if (dispatcher.getRoot().getChild(rootName) != null) {
                    if (rt != null) {
                        rt.diagnostics().warn("CMD_ROOT_CONFLICT",
                            "Skipped server command /" + rootName + " from " + ownerMod + ": root already registered");
                    }
                    continue;
                }
                LiteralArgumentBuilder<CommandSourceStack> root = buildServerLiteral(
                    def.nodes(), children, 0, rootName, ownerMod, canonicalRoot, canonicalRoot, store);
                dispatcher.register(root);
                roots.add(rootName);
                registeredAny = true;
                count++;
            }
            if (CommandTreeCodec.isValidToken(canonicalRoot)) {
                rootOwners.putIfAbsent(canonicalRoot, registeredAny ? ownerMod : "");
            }
        }
        registeredServerRoots = java.util.Set.copyOf(roots);
        if (store != null) {
            store.setRegisteredRoots(CommandTreeCodec.SIDE_SERVER, rootOwners);
        }
        return count;
    }

    /** Registers all {@code SIDE_CLIENT} definitions onto the client {@link SuggestionBox} dispatcher. */
    public static int registerClientCommands(
        CommandDispatcher<SuggestionContext> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt
    ) {
        return registerClientCommands(dispatcher, defs, rt, rt != null ? rt.commandSuggestions() : null);
    }

    static int registerClientCommands(
        CommandDispatcher<SuggestionContext> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt,
        CommandSuggestions store
    ) {
        if (dispatcher == null || defs == null || defs.isEmpty()) {
            if (store != null) {
                store.setRegisteredRoots(CommandTreeCodec.SIDE_CLIENT, Map.of());
            }
            return 0;
        }
        PermissionProviderCheck<SuggestionContext> restricted =
            Commands.hasPermission(SuggestionBox.RESTRICTED_COMMAND_CHECK);
        Map<String, String> rootOwners = new LinkedHashMap<>();
        int count = 0;
        for (CommandDef def : defs) {
            if (def.side() != CommandTreeCodec.SIDE_CLIENT || def.nodes().isEmpty()) continue;
            String canonicalRoot = def.rootName();
            String ownerMod = def.ownerMod();
            List<String> names = new ArrayList<>(1 + def.aliases().size());
            names.add(canonicalRoot);
            names.addAll(def.aliases());
            List<List<Integer>> children = buildChildren(def.nodes());
            boolean registeredAny = false;
            for (String rootName : names) {
                if (!CommandTreeCodec.isValidToken(rootName) || CommandTreeCodec.isReservedRoot(rootName)) continue;
                if (dispatcher.getRoot().getChild(rootName) != null) {
                    if (rt != null) {
                        rt.diagnostics().warn("CMD_ROOT_CONFLICT",
                            "Skipped client command /" + rootName + " from " + ownerMod + ": root already registered");
                    }
                    continue;
                }
                LiteralArgumentBuilder<SuggestionContext> root = buildClientLiteral(
                    def.nodes(), children, 0, rootName, ownerMod, canonicalRoot, canonicalRoot, store, restricted);
                dispatcher.register(root);
                registeredAny = true;
                count++;
            }
            if (CommandTreeCodec.isValidToken(canonicalRoot)) {
                rootOwners.putIfAbsent(canonicalRoot, registeredAny ? ownerMod : "");
            }
        }
        if (store != null) {
            store.setRegisteredRoots(CommandTreeCodec.SIDE_CLIENT, rootOwners);
        }
        return count;
    }

    /** Returns {@code true} while executing a registered server command via Brigadier's {@code .executes}. */
    static boolean isInBrigadierExec() {
        return Boolean.TRUE.equals(IN_BRIGADIER_EXEC.get());
    }

    /** Returns {@code true} when {@code command}'s leading root was registered into server Brigadier. */
    static boolean isRegisteredServerRoot(String command) {
        java.util.Set<String> roots = registeredServerRoots;
        if (roots.isEmpty()) return false;
        return roots.contains(CommandTreeCodec.extractRoot(command));
    }

    static boolean shouldAttachSuggestionProvider(NodeDef nd) {
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return false;
        }
        return !nd.suggestions().isEmpty()
            || nd.suggest() != CommandTreeCodec.SUGGEST_NONE
            || CommandTreeCodec.supportsDynamicSuggestions(nd.kind());
    }

    /**
     * Answers Brigadier tab completion directly from the host's cached {@link CommandSuggestions},
     * falling back to static manifest {@code suggestions} and built-in {@code suggest} sources.
     * Never invokes native or mod code.
     */
    static CompletableFuture<Suggestions> suggestForNode(
        CommandSuggestions store,
        int side,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argName,
        List<String> staticSugs,
        int suggestSource,
        MinecraftServer srv,
        SuggestionContext source,
        SuggestionsBuilder builder
    ) {
        int playerId = 0;
        if (side == CommandTreeCodec.SIDE_SERVER && source != null && source.entity() instanceof ServerPlayer sp) {
            playerId = sp.getId();
        }
        return suggestForNodeWithPlayer(
            store, side, ownerMod, canonicalRoot, parentPath, argName,
            staticSugs, suggestSource, playerId, srv, source, builder);
    }

    static CompletableFuture<Suggestions> suggestForNodeWithPlayer(
        CommandSuggestions store,
        int side,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argName,
        List<String> staticSugs,
        int suggestSource,
        int playerId,
        MinecraftServer srv,
        SuggestionContext source,
        SuggestionsBuilder builder
    ) {
        if (store != null) {
            List<String> dyn = store.resolve(side, ownerMod, canonicalRoot, parentPath, argName, playerId);
            if (dyn != null) {
                return SuggestionContext.suggest(dyn, builder);
            }
        }
        if (suggestSource == CommandTreeCodec.SUGGEST_NONE) {
            return staticSugs.isEmpty() ? builder.buildFuture() : SuggestionContext.suggest(staticSugs, builder);
        }
        if (!staticSugs.isEmpty()) {
            SuggestionContext.suggest(staticSugs, builder);
        }
        return switch (suggestSource) {
            case CommandTreeCodec.SUGGEST_ITEMS ->
                SuggestionContext.suggestResource(BuiltInRegistries.ITEM.keySet(), builder);
            case CommandTreeCodec.SUGGEST_ENTITIES ->
                SuggestionContext.suggestResource(BuiltInRegistries.ENTITY_TYPE.keySet(), builder);
            case CommandTreeCodec.SUGGEST_BLOCKS ->
                SuggestionContext.suggestResource(BuiltInRegistries.BLOCK.keySet(), builder);
            case CommandTreeCodec.SUGGEST_PLAYERS -> {
                Collection<String> names = source != null
                    ? source.onlinePlayerNames()
                    : (srv != null ? List.of(srv.getPlayerNames()) : List.of());
                yield SuggestionContext.suggest(names, builder);
            }
            default -> builder.buildFuture();
        };
    }

    private static int executeServer(CommandContext<CommandSourceStack> ctx) {
        String input = ctx.getInput();
        int start = 0;
        List<ParsedCommandNode<CommandSourceStack>> parsed = ctx.getNodes();
        if (parsed != null && !parsed.isEmpty()) {
            start = Math.max(0, Math.min(input.length(), parsed.get(0).getRange().getStart()));
        } else {
            start = Math.max(0, Math.min(input.length(), ctx.getRange().getStart()));
        }
        String sub = Commands.trimOptionalPrefix(input.substring(start));
        boolean prev = isInBrigadierExec();
        IN_BRIGADIER_EXEC.set(Boolean.TRUE);
        try {
            return Mc264Adapter.onCommand(ctx.getSource(), sub) ? 1 : 0;
        } finally {
            IN_BRIGADIER_EXEC.set(prev);
        }
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildServerLiteral(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String nameOverride,
        String ownerMod,
        String canonicalRoot,
        String nodePath,
        CommandSuggestions store
    ) {
        NodeDef nd = nodes.get(idx);
        LiteralArgumentBuilder<CommandSourceStack> b = Commands.literal(nameOverride);
        applyServerPerm(b, nd.permLevel());
        if (nd.executable()) {
            b.executes(Mc264Brigadier::executeServer);
        }
        for (int ci : children.get(idx)) {
            b.then(buildServerNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, store));
        }
        return b;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<CommandSourceStack, ?> buildServerNode(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        CommandSuggestions store
    ) {
        NodeDef nd = nodes.get(idx);
        String nodePath = parentPath + " " + nd.name();
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return buildServerLiteral(nodes, children, idx, nd.name(), ownerMod, canonicalRoot, nodePath, store);
        }
        RequiredArgumentBuilder b = Commands.argument(nd.name(), (ArgumentType) toArgumentType(nd));
        applyServerPerm(b, nd.permLevel());
        if (shouldAttachSuggestionProvider(nd)) {
            final String argName = nd.name();
            final List<String> sugs = nd.suggestions();
            final int suggestSrc = nd.suggest();
            b.suggests(SuggestionProviders.serverOnly((srv, ctx, builder) ->
                suggestForNode(store, CommandTreeCodec.SIDE_SERVER, ownerMod, canonicalRoot,
                    parentPath, argName, sugs, suggestSrc, srv, ctx.getSource(), builder)));
        }
        if (nd.executable()) {
            b.executes(Mc264Brigadier::executeServer);
        }
        for (int ci : children.get(idx)) {
            b.then(buildServerNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, store));
        }
        return b;
    }

    private static LiteralArgumentBuilder<SuggestionContext> buildClientLiteral(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String nameOverride,
        String ownerMod,
        String canonicalRoot,
        String nodePath,
        CommandSuggestions store,
        PermissionProviderCheck<SuggestionContext> restricted
    ) {
        NodeDef nd = nodes.get(idx);
        LiteralArgumentBuilder<SuggestionContext> b = LiteralArgumentBuilder.<SuggestionContext>literal(nameOverride)
            .requires(restricted);
        if (nd.executable()) {
            b.executes(CLIENT_NOOP);
        }
        for (int ci : children.get(idx)) {
            b.then(buildClientNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, store, restricted));
        }
        return b;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<SuggestionContext, ?> buildClientNode(
        List<NodeDef> nodes,
        List<List<Integer>> children,
        int idx,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        CommandSuggestions store,
        PermissionProviderCheck<SuggestionContext> restricted
    ) {
        NodeDef nd = nodes.get(idx);
        String nodePath = parentPath + " " + nd.name();
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return buildClientLiteral(
                nodes, children, idx, nd.name(), ownerMod, canonicalRoot, nodePath, store, restricted);
        }
        RequiredArgumentBuilder b = RequiredArgumentBuilder.argument(nd.name(), (ArgumentType) toArgumentType(nd));
        b.requires(restricted);
        if (shouldAttachSuggestionProvider(nd)) {
            final String argName = nd.name();
            final List<String> sugs = nd.suggestions();
            final int suggestSrc = nd.suggest();
            b.suggests((ctx, builder) -> {
                Object rawSrc = ctx.getSource();
                SuggestionContext src = rawSrc instanceof SuggestionContext sc ? sc : null;
                return suggestForNode(store, CommandTreeCodec.SIDE_CLIENT, ownerMod, canonicalRoot,
                    parentPath, argName, sugs, suggestSrc, null, src, builder);
            });
        }
        if (nd.executable()) {
            b.executes(CLIENT_NOOP);
        }
        for (int ci : children.get(idx)) {
            b.then(buildClientNode(nodes, children, ci, ownerMod, canonicalRoot, nodePath, store, restricted));
        }
        return b;
    }

    private static void applyServerPerm(ArgumentBuilder<CommandSourceStack, ?> b, int permLevel) {
        Permission p = switch (permLevel) {
            case 1 -> Permissions.COMMANDS_MODERATOR;
            case 2 -> Permissions.COMMANDS_GAMEMASTER;
            case 3 -> Permissions.COMMANDS_ADMIN;
            case 4 -> Permissions.COMMANDS_OWNER;
            default -> null;
        };
        if (p != null) {
            b.requires(Commands.hasPermission(new PermissionCheck.Require(p)));
        }
    }

    static ArgumentType<?> toArgumentType(NodeDef nd) {
        return switch (nd.kind()) {
            case CommandTreeCodec.KIND_BOOL -> BooleanArgument.bool();
            case CommandTreeCodec.KIND_INT -> {
                int lo = nd.hasMin() ? (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, nd.minLong())) : Integer.MIN_VALUE;
                int hi = nd.hasMax() ? (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, nd.maxLong())) : Integer.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? IntegerArgument.integer(lo, hi) : IntegerArgument.integer();
            }
            case CommandTreeCodec.KIND_LONG -> {
                long lo = nd.hasMin() ? nd.minLong() : Long.MIN_VALUE;
                long hi = nd.hasMax() ? nd.maxLong() : Long.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? LongArgument.longArg(lo, hi) : LongArgument.longArg();
            }
            case CommandTreeCodec.KIND_FLOAT -> {
                float lo = nd.hasMin() ? (float) Math.max(-Float.MAX_VALUE, Math.min(Float.MAX_VALUE, nd.minDouble())) : -Float.MAX_VALUE;
                float hi = nd.hasMax() ? (float) Math.max(-Float.MAX_VALUE, Math.min(Float.MAX_VALUE, nd.maxDouble())) : Float.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? FloatArgument.floatArg(lo, hi) : FloatArgument.floatArg();
            }
            case CommandTreeCodec.KIND_DOUBLE -> {
                double lo = nd.hasMin() ? nd.minDouble() : -Double.MAX_VALUE;
                double hi = nd.hasMax() ? nd.maxDouble() : Double.MAX_VALUE;
                yield nd.hasMin() || nd.hasMax() ? DoubleArgument.doubleArg(lo, hi) : DoubleArgument.doubleArg();
            }
            case CommandTreeCodec.KIND_WORD -> StringArgument.word();
            case CommandTreeCodec.KIND_STRING -> StringArgument.string();
            case CommandTreeCodec.KIND_GREEDY -> StringArgument.greedyString();
            case CommandTreeCodec.KIND_IDENT -> IdentifierArgument.id();
            case CommandTreeCodec.KIND_BLOCK_POS -> BlockPosArgument.blockPos();
            case CommandTreeCodec.KIND_VEC3 -> Vec3Argument.vec3();
            case CommandTreeCodec.KIND_PLAYER -> EntityArgument.player();
            case CommandTreeCodec.KIND_PLAYERS -> EntityArgument.players();
            case CommandTreeCodec.KIND_ENTITY -> EntityArgument.entity();
            case CommandTreeCodec.KIND_ENTITIES -> EntityArgument.entities();
            case CommandTreeCodec.KIND_UUID -> UuidArgument.uuid();
            default -> StringArgument.word();
        };
    }

    private static List<List<Integer>> buildChildren(List<NodeDef> nodes) {
        List<List<Integer>> out = new ArrayList<>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) out.add(new ArrayList<>());
        for (int i = 1; i < nodes.size(); i++) {
            out.get(nodes.get(i).parent()).add(i);
        }
        return out;
    }
}
