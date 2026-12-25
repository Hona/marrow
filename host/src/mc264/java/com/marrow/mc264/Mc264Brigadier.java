package com.marrow.mc264;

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
import java.util.ArrayList;
import java.util.List;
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
        if (dispatcher == null || defs == null || defs.isEmpty()) {
            registeredServerRoots = java.util.Set.of();
            return 0;
        }
        java.util.Set<String> roots = new java.util.LinkedHashSet<>();
        int count = 0;
        for (CommandDef def : defs) {
            if (def.side() != CommandTreeCodec.SIDE_SERVER || def.nodes().isEmpty()) continue;
            List<String> names = new ArrayList<>(1 + def.aliases().size());
            names.add(def.rootName());
            names.addAll(def.aliases());
            List<List<Integer>> children = buildChildren(def.nodes());
            for (String rootName : names) {
                if (!CommandTreeCodec.isValidToken(rootName) || CommandTreeCodec.isReservedRoot(rootName)) continue;
                if (dispatcher.getRoot().getChild(rootName) != null) {
                    if (rt != null) {
                        rt.diagnostics().warn("CMD_ROOT_CONFLICT",
                            "Skipped server command /" + rootName + " from " + def.ownerMod() + ": root already registered");
                    }
                    continue;
                }
                LiteralArgumentBuilder<CommandSourceStack> root = buildServerLiteral(def.nodes(), children, 0, rootName);
                dispatcher.register(root);
                roots.add(rootName);
                count++;
            }
        }
        registeredServerRoots = java.util.Set.copyOf(roots);
        return count;
    }

    /** Registers all {@code SIDE_CLIENT} definitions onto the client {@link SuggestionBox} dispatcher. */
    public static int registerClientCommands(
        CommandDispatcher<SuggestionContext> dispatcher,
        List<CommandDef> defs,
        HostCoreRuntime rt
    ) {
        if (dispatcher == null || defs == null || defs.isEmpty()) return 0;
        PermissionProviderCheck<SuggestionContext> restricted =
            Commands.hasPermission(SuggestionBox.RESTRICTED_COMMAND_CHECK);
        int count = 0;
        for (CommandDef def : defs) {
            if (def.side() != CommandTreeCodec.SIDE_CLIENT || def.nodes().isEmpty()) continue;
            List<String> names = new ArrayList<>(1 + def.aliases().size());
            names.add(def.rootName());
            names.addAll(def.aliases());
            List<List<Integer>> children = buildChildren(def.nodes());
            for (String rootName : names) {
                if (!CommandTreeCodec.isValidToken(rootName) || CommandTreeCodec.isReservedRoot(rootName)) continue;
                if (dispatcher.getRoot().getChild(rootName) != null) {
                    if (rt != null) {
                        rt.diagnostics().warn("CMD_ROOT_CONFLICT",
                            "Skipped client command /" + rootName + " from " + def.ownerMod() + ": root already registered");
                    }
                    continue;
                }
                LiteralArgumentBuilder<SuggestionContext> root =
                    buildClientLiteral(def.nodes(), children, 0, rootName, restricted);
                dispatcher.register(root);
                count++;
            }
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
        List<NodeDef> nodes, List<List<Integer>> children, int idx, String nameOverride
    ) {
        NodeDef nd = nodes.get(idx);
        LiteralArgumentBuilder<CommandSourceStack> b = Commands.literal(nameOverride);
        applyServerPerm(b, nd.permLevel());
        if (nd.executable()) {
            b.executes(Mc264Brigadier::executeServer);
        }
        for (int ci : children.get(idx)) {
            b.then(buildServerNode(nodes, children, ci));
        }
        return b;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<CommandSourceStack, ?> buildServerNode(
        List<NodeDef> nodes, List<List<Integer>> children, int idx
    ) {
        NodeDef nd = nodes.get(idx);
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return buildServerLiteral(nodes, children, idx, nd.name());
        }
        RequiredArgumentBuilder b = Commands.argument(nd.name(), (ArgumentType) toArgumentType(nd));
        applyServerPerm(b, nd.permLevel());
        if (!nd.suggestions().isEmpty()) {
            final List<String> sugs = nd.suggestions();
            b.suggests(SuggestionProviders.serverOnly((srv, ctx, builder) -> SuggestionContext.suggest(sugs, builder)));
        }
        if (nd.executable()) {
            b.executes(Mc264Brigadier::executeServer);
        }
        for (int ci : children.get(idx)) {
            b.then(buildServerNode(nodes, children, ci));
        }
        return b;
    }

    private static LiteralArgumentBuilder<SuggestionContext> buildClientLiteral(
        List<NodeDef> nodes, List<List<Integer>> children, int idx, String nameOverride,
        PermissionProviderCheck<SuggestionContext> restricted
    ) {
        NodeDef nd = nodes.get(idx);
        LiteralArgumentBuilder<SuggestionContext> b = LiteralArgumentBuilder.<SuggestionContext>literal(nameOverride)
            .requires(restricted);
        if (nd.executable()) {
            b.executes(CLIENT_NOOP);
        }
        for (int ci : children.get(idx)) {
            b.then(buildClientNode(nodes, children, ci, restricted));
        }
        return b;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ArgumentBuilder<SuggestionContext, ?> buildClientNode(
        List<NodeDef> nodes, List<List<Integer>> children, int idx,
        PermissionProviderCheck<SuggestionContext> restricted
    ) {
        NodeDef nd = nodes.get(idx);
        if (nd.kind() == CommandTreeCodec.KIND_LITERAL) {
            return buildClientLiteral(nodes, children, idx, nd.name(), restricted);
        }
        RequiredArgumentBuilder b = RequiredArgumentBuilder.argument(nd.name(), (ArgumentType) toArgumentType(nd));
        b.requires(restricted);
        if (!nd.suggestions().isEmpty()) {
            final List<String> sugs = nd.suggestions();
            b.suggests((ctx, builder) -> SuggestionContext.suggest(sugs, builder));
        }
        if (nd.executable()) {
            b.executes(CLIENT_NOOP);
        }
        for (int ci : children.get(idx)) {
            b.then(buildClientNode(nodes, children, ci, restricted));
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