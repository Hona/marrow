package com.marrow.hostcore;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fails closed if any two internal {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes collide,
 * escape their reserved range, overlap across dispatch predicates, or drift between Java and Blood.
 * Also guards uniqueness of {@link HostQueryCodec}{@code .OP_*} and {@link PlayerOpsCodec}{@code .SUB_*}.
 */
public final class SyncOpRegistryTest {
    private static final Pattern JAVA_SYNC_CONST = Pattern.compile(
        "\\bstatic\\s+final\\s+int\\s+(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\s*=\\s*(-?\\d+)\\s*;"
    );
    private static final Pattern BLOOD_SYNC_CONST = Pattern.compile(
        "\\b(?:pub|priv)\\s+const\\s+(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\s*:\\s*u32\\s*=\\s*(\\d+)u32\\b"
    );
    private static final Pattern BLOOD_DIRECT_MSYS_SYNC_CALL = Pattern.compile(
        "\\bmsys_host_sync_call\\s*\\("
    );
    private static final Pattern BLOOD_RAW_SYNC_CALL = Pattern.compile(
        "\\b(?:msys_host_sync_call|rt_host_sync_call_(?:read|mut)(?:_ctx)?)\\s*\\(\\s*[^,]+,\\s*(\\d+(?:u32)?)\\s*,"
    );
    private static final Pattern BLOOD_TYPED_SYNC_CALL = Pattern.compile(
        "\\brt_host_sync_call_(read|mut)(?:_ctx)?\\s*\\(\\s*[^,]+,\\s*(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\s*,"
    );
    private static final Pattern BLOOD_OP_EQ_CONST = Pattern.compile(
        "\\bop\\s*==\\s*(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\b"
    );
    private static final Pattern BLOOD_LINE_COMMENT = Pattern.compile("//[^\\r\\n]*");

    private record TypedSyncCall(String file, String kind, String opName) {}

    private static int checks;

    private SyncOpRegistryTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[SyncOpRegistryTest] " + msg);
        }
    }

    private static boolean isSyncOpcodeName(String name) {
        if (name.startsWith("HC_ERR_") || name.endsWith("_BASE") || name.endsWith("_END")) {
            return false;
        }
        return name.startsWith("SYNC_OP_") || name.startsWith("HC_");
    }

    private static String canonicalBloodName(String javaOwnerSimple, String javaField) {
        if ("PublishedSlotTable".equals(javaOwnerSimple) && javaField.startsWith("SYNC_OP_")) {
            return "SYNC_OP_CONTAINER_" + javaField.substring("SYNC_OP_".length());
        }
        return javaField;
    }

    private static void checkReflectedClass(
        Class<?> cls,
        int minInclusive,
        int maxInclusive,
        Map<Integer, String> seen
    ) throws IllegalAccessException {
        int found = 0;
        for (Field f : cls.getDeclaredFields()) {
            int mods = f.getModifiers();
            if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods) || f.getType() != int.class) {
                continue;
            }
            String name = f.getName();
            if (!isSyncOpcodeName(name)) {
                continue;
            }
            int val = f.getInt(null);
            String label = cls.getSimpleName() + "." + name;
            check(val >= minInclusive && val <= maxInclusive,
                label + "=" + val + " outside reserved range " + minInclusive + ".." + maxInclusive);
            String prev = seen.put(val, label);
            check(prev == null, "CFG_HOST_SYNC_CALL collision on op " + val + ": " + prev + " vs " + label);
            found++;
        }
        check(found > 0, "expected at least one sync opcode constant on " + cls.getSimpleName());
    }

    private static void checkUniqueIntPrefix(Class<?> cls, String prefix) throws IllegalAccessException {
        Map<Integer, String> seen = new TreeMap<>();
        int found = 0;
        for (Field f : cls.getDeclaredFields()) {
            int mods = f.getModifiers();
            if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods) || f.getType() != int.class) {
                continue;
            }
            String name = f.getName();
            if (!name.startsWith(prefix)) {
                continue;
            }
            int val = f.getInt(null);
            String label = cls.getSimpleName() + "." + name;
            check(val > 0, label + "=" + val + " must be positive");
            String prev = seen.put(val, label);
            check(prev == null, cls.getSimpleName() + " collision on " + val + ": " + prev + " vs " + label);
            found++;
        }
        check(found > 0, "expected at least one " + prefix + "* constant on " + cls.getSimpleName());
    }

    private static Path findRepoRoot() {
        Path cur = Paths.get("").toAbsolutePath().normalize();
        for (int i = 0; i < 8 && cur != null; i++) {
            if (Files.isDirectory(cur.resolve("packages").resolve("runtime"))
                && Files.isDirectory(cur.resolve("host").resolve("src").resolve("main").resolve("java"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static void scanJavaDir(
        Path dir,
        Map<Integer, String> byVal,
        Map<String, Integer> byCanonicalName
    ) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String fn = file.getFileName().toString();
                if (!fn.endsWith(".java")) {
                    return FileVisitResult.CONTINUE;
                }
                String owner = fn.substring(0, fn.length() - ".java".length());
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = JAVA_SYNC_CONST.matcher(text);
                while (m.find()) {
                    String name = m.group(1);
                    if (!isSyncOpcodeName(name)) {
                        continue;
                    }
                    int val = Integer.parseInt(m.group(2));
                    String label = owner + "." + name;
                    check(val > 0, "Java sync opcode must be positive: " + label + "=" + val);
                    String prev = byVal.put(val, label);
                    check(prev == null,
                        "Java CFG_HOST_SYNC_CALL collision on op " + val + ": " + prev + " vs " + label);
                    String canon = canonicalBloodName(owner, name);
                    Integer prevVal = byCanonicalName.put(canon, val);
                    check(prevVal == null, "Duplicate Java canonical sync opcode name: " + canon);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static Set<String> parseSyncOpPredicate(String text, String fnName) {
        String marker = "fn " + fnName + "(op: u32) -> bool {";
        int start = text.indexOf(marker);
        check(start >= 0, "missing " + fnName + " in packages/runtime/sim_sink.blood");
        if (start < 0) {
            return Set.of();
        }
        int bodyStart = start + marker.length();
        int depth = 1;
        int idx = bodyStart;
        while (idx < text.length() && depth > 0) {
            char c = text.charAt(idx++);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            }
        }
        check(depth == 0, "unterminated body for " + fnName + " in sim_sink.blood");
        String body = BLOOD_LINE_COMMENT.matcher(text.substring(bodyStart, idx - 1)).replaceAll("");
        Set<String> ops = new LinkedHashSet<>();
        Matcher m = BLOOD_OP_EQ_CONST.matcher(body);
        while (m.find()) {
            String name = m.group(1);
            check(ops.add(name), "duplicate sync opcode " + name + " in " + fnName);
        }
        check(!ops.isEmpty(), "expected at least one sync opcode in " + fnName);
        return ops;
    }

    private static void scanBloodDir(
        Path dir,
        Map<Integer, String> byVal,
        Map<String, Integer> byName,
        List<TypedSyncCall> typedCalls,
        int[] simSinkDirectCalls
    ) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String fn = file.getFileName().toString();
                if (!fn.endsWith(".blood")) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = dir.relativize(file).toString().replace('\\', '/');
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = BLOOD_SYNC_CONST.matcher(text);
                while (m.find()) {
                    String name = m.group(1);
                    if (!isSyncOpcodeName(name)) {
                        continue;
                    }
                    int val = Integer.parseInt(m.group(2));
                    String label = fn + ":" + name;
                    check(val > 0, "Blood sync opcode must be positive: " + label + "=" + val);
                    String prev = byVal.put(val, label);
                    check(prev == null,
                        "Blood CFG_HOST_SYNC_CALL collision on op " + val + ": " + prev + " vs " + label);
                    Integer prevVal = byName.put(name, val);
                    check(prevVal == null, "Duplicate Blood sync opcode name: " + name);
                }
                if (!fn.endsWith("_tests.blood") && !fn.endsWith("_test.blood")) {
                    String code = BLOOD_LINE_COMMENT.matcher(text).replaceAll("");
                    Matcher raw = BLOOD_RAW_SYNC_CALL.matcher(code);
                    while (raw.find()) {
                        check(false, rel + " passes raw numeric literal " + raw.group(1)
                            + " to host sync call; use a named SYNC_OP_* or HC_* constant");
                    }
                    boolean allowDirect = "runtime/sim_sink.blood".equals(rel)
                        || "engine/sys/lib.blood".equals(rel);
                    Matcher direct = BLOOD_DIRECT_MSYS_SYNC_CALL.matcher(code);
                    while (direct.find()) {
                        if ("runtime/sim_sink.blood".equals(rel)) {
                            simSinkDirectCalls[0]++;
                        }
                        check(allowDirect, rel + " calls msys_host_sync_call directly; route through "
                            + "rt_host_sync_call_read / rt_host_sync_call_mut in sim_sink.blood");
                    }
                    Matcher typed = BLOOD_TYPED_SYNC_CALL.matcher(code);
                    while (typed.find()) {
                        typedCalls.add(new TypedSyncCall(rel, typed.group(1), typed.group(2)));
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static void main(String[] args) throws Exception {
        // 1. Reflected constants stay inside their canonical reserved ranges with zero overlap.
        Map<Integer, String> reflected = new TreeMap<>();
        checkReflectedClass(PlayerOpsCodec.class,
            PlayerOpsCodec.PLAYER_SYNC_OP_BASE, PlayerOpsCodec.PLAYER_SYNC_OP_END, reflected);
        checkReflectedClass(PublishedSlotTable.class,
            PublishedSlotTable.CONTAINER_SYNC_OP_BASE, PublishedSlotTable.CONTAINER_SYNC_OP_END, reflected);
        checkReflectedClass(HostCallCodec.class,
            HostCallCodec.HC_BLOCK_OPS_BASE, HostCallCodec.HC_BLOCK_OPS_END, reflected);
        checkReflectedClass(DebugScreenCodec.class,
            DebugScreenCodec.DEBUG_SYNC_OP_BASE, DebugScreenCodec.DEBUG_SYNC_OP_END, reflected);
        checkReflectedClass(WearablesCodec.class,
            WearablesCodec.WEARABLES_SYNC_OP_BASE, WearablesCodec.WEARABLES_SYNC_OP_END, reflected);
        checkReflectedClass(ClientVfxCodec.class,
            ClientVfxCodec.CLIENT_VFX_SYNC_OP_BASE, ClientVfxCodec.CLIENT_VFX_SYNC_OP_END, reflected);
        checkReflectedClass(CombatEntityCodec.class,
            CombatEntityCodec.COMBAT_ENTITY_SYNC_OP_BASE, CombatEntityCodec.COMBAT_ENTITY_SYNC_OP_END, reflected);
        checkReflectedClass(ClientMediaCodec.class,
            ClientMediaCodec.CLIENT_MEDIA_SYNC_OP_BASE, ClientMediaCodec.CLIENT_MEDIA_SYNC_OP_END, reflected);
        checkReflectedClass(WorldGenCodec.class,
            WorldGenCodec.WORLDGEN_SYNC_OP_BASE, WorldGenCodec.WORLDGEN_SYNC_OP_END, reflected);
        checkReflectedClass(CommandResults.class,
            CommandResults.COMMAND_SYNC_OP_BASE, CommandResults.COMMAND_SYNC_OP_END, reflected);
        checkReflectedClass(CommandSuggestions.class,
            CommandSuggestions.SUGGEST_SYNC_OP_BASE, CommandSuggestions.SUGGEST_SYNC_OP_END, reflected);

        // 2. Dispatch predicates used by Mc264Adapter are pairwise disjoint across 0..1000.
        for (int op = 0; op <= 1000; op++) {
            int hits = 0;
            if (PlayerOpsCodec.isPlayerSyncOp(op)) hits++;
            if (PublishedSlotTable.isContainerSyncOp(op)) hits++;
            if (HostCallCodec.isHostCallOp(op)) hits++;
            if (DebugScreenCodec.isDebugSyncOp(op)) hits++;
            if (WearablesCodec.isClientSyncOp(op)) hits++;
            if (WearablesCodec.isAttrSyncOp(op)) hits++;
            if (ClientVfxCodec.isClientSyncOp(op)) hits++;
            if (ClientVfxCodec.isCommonSyncOp(op)) hits++;
            if (CombatEntityCodec.isCombatEntitySyncOp(op)) hits++;
            if (ClientMediaCodec.isClientSyncOp(op)) hits++;
            if (ClientMediaCodec.isCommonSyncOp(op)) hits++;
            if (WorldGenCodec.isWorldGenSyncOp(op)) hits++;
            if (CommandResults.isCommandSyncOp(op)) hits++;
            if (CommandSuggestions.isSuggestSyncOp(op)) hits++;
            check(hits <= 1, "multiple CFG_HOST_SYNC_CALL dispatch predicates claimed op " + op);
        }
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS), "entity_details routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT), "spawn_entity_nbt routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE), "player_set_game_mode routed to playerOps");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DROP_HELD), "local_player_drop_held routed to clientMedia");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT), "entity_eye_height routed to playerOps");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_STRUCTURES_AT), "structures_at routed to worldGen");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK), "player_use_block routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN), "player_respawn routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_INFO), "villager_info routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK), "villager_restock routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX), "entity_effects_ex routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER), "entity_drop_timer routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE), "entity_block_state routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING), "zombie_villager_converting routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS), "zombie_villager_conversion_ticks routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO), "entity_pose_info routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE), "copper_golem_weather_state routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED), "copper_golem_is_waxed routed to playerOps");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS), "entity_details not shadowed");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_BLOCK_SOUNDS), "block_sounds not shadowed");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CONTAINER_NAME), "container_name routed to hostCall");
        check(!HostCallCodec.isHostCallOp(DebugScreenCodec.SYNC_OP_DEBUG_OVERLAY_STATE), "debug op not in hostCall range");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_LID_SET), "block_lid_set routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CAMPFIRE_INFO), "campfire_info routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_DESTROY_INFO), "block_destroy_info routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SIGN_IS_WAXED), "sign_is_waxed routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS), "trial_spawner_cooldown_ticks routed to hostCall");
        check(!HostCallCodec.isHostCallOp(300), "op 300 not swallowed by hostCall range");

        // 3. Sibling internal opcode namespaces stay collision-free.
        checkUniqueIntPrefix(HostQueryCodec.class, "OP_");
        checkUniqueIntPrefix(PlayerOpsCodec.class, "SUB_");
        checkUniqueIntPrefix(DebugScreenCodec.class, "OPT_");

        // 4. Full-tree Java <-> Blood scan catches newly added codec classes and cross-language drift.
        Path repo = findRepoRoot();
        check(repo != null, "could not locate repository root from " + Paths.get("").toAbsolutePath());
        Map<Integer, String> javaByVal = new TreeMap<>();
        Map<String, Integer> javaByCanon = new LinkedHashMap<>();
        scanJavaDir(repo.resolve("host/src/main/java"), javaByVal, javaByCanon);
        scanJavaDir(repo.resolve("host/src/mc264/java"), javaByVal, javaByCanon);

        Map<Integer, String> bloodByVal = new TreeMap<>();
        Map<String, Integer> bloodByName = new LinkedHashMap<>();
        List<TypedSyncCall> typedCalls = new ArrayList<>();
        int[] simSinkDirectCalls = new int[1];
        scanBloodDir(repo.resolve("packages"), bloodByVal, bloodByName, typedCalls, simSinkDirectCalls);

        check(javaByVal.size() >= reflected.size(),
            "source scan found fewer Java sync ops (" + javaByVal.size() + ") than reflection (" + reflected.size() + ")");
        for (Map.Entry<String, Integer> e : javaByCanon.entrySet()) {
            Integer bv = bloodByName.get(e.getKey());
            check(bv != null, "Java sync opcode " + e.getKey() + "=" + e.getValue() + " missing in Blood");
            check(bv != null && bv.intValue() == e.getValue().intValue(),
                "Java/Blood sync opcode mismatch for " + e.getKey() + ": Java=" + e.getValue() + " Blood=" + bv);
        }
        for (Map.Entry<String, Integer> e : bloodByName.entrySet()) {
            Integer jv = javaByCanon.get(e.getKey());
            check(jv != null, "Blood sync opcode " + e.getKey() + "=" + e.getValue() + " missing in Java");
        }

        // 5. Every sync opcode must be classified as read-only or mutating in sim_sink.blood,
        // and all non-test Blood call sites must funnel through rt_host_sync_call_{read,mut}.
        check(simSinkDirectCalls[0] == 2,
            "expected exactly 2 direct msys_host_sync_call sites in sim_sink.blood, found "
                + simSinkDirectCalls[0]);
        String simSinkText = Files.readString(
            repo.resolve("packages/runtime/sim_sink.blood"), StandardCharsets.UTF_8);
        Set<String> readOnlyOps = parseSyncOpPredicate(simSinkText, "rt_host_sync_op_is_read_only");
        Set<String> mutatingOps = parseSyncOpPredicate(simSinkText, "rt_host_sync_op_is_mutating");
        for (String name : readOnlyOps) {
            check(bloodByName.containsKey(name),
                "unknown sync opcode in rt_host_sync_op_is_read_only: " + name);
            check(!mutatingOps.contains(name),
                "sync opcode listed as both read-only and mutating: " + name);
        }
        for (String name : mutatingOps) {
            check(bloodByName.containsKey(name),
                "unknown sync opcode in rt_host_sync_op_is_mutating: " + name);
        }
        for (Map.Entry<String, Integer> e : bloodByName.entrySet()) {
            String name = e.getKey();
            check(readOnlyOps.contains(name) || mutatingOps.contains(name),
                "unclassified sync opcode " + name + "=" + e.getValue()
                    + ": add to rt_host_sync_op_is_read_only or rt_host_sync_op_is_mutating in sim_sink.blood");
        }
        check(mutatingOps.contains("SYNC_OP_POLL_INTERCEPTED_PARTICLES"),
            "SYNC_OP_POLL_INTERCEPTED_PARTICLES drains host queue and must be mutating");
        check(mutatingOps.contains("SYNC_OP_CONTAINER_DRAIN_DELTAS"),
            "SYNC_OP_CONTAINER_DRAIN_DELTAS drains host deltas and must be mutating");
        check(mutatingOps.contains("SYNC_OP_DAMAGE_PLAYER_ITEM"), "damage_player_item must be mutating");
        check(mutatingOps.contains("HC_PLACE_BLOCK_AS"), "place_block_as must be mutating");
        check(mutatingOps.contains("HC_SET_BLOCK_FLAGS"), "set_block_flags must be mutating");
        check(mutatingOps.contains("HC_LEVEL_EVENT"), "level_event must be mutating");
        check(mutatingOps.contains("HC_SET_BLOCK_IMITATE"), "set_block_imitate must be mutating");
        check(mutatingOps.contains("SYNC_OP_CLIENT_OPTION_INT_SET"), "client_option_int_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHAT_INPUT_SET"), "chat_input_set must be mutating");
        check(readOnlyOps.contains("SYNC_OP_CHAT_INPUT_GET"), "chat_input_get must stay read-only");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET), "chat_input_get routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET), "chat_input_set routed to debugSync");
        check(mutatingOps.contains("SYNC_OP_EXPLODE"), "explode must be mutating");
        check(mutatingOps.contains("SYNC_OP_SPAWN_ENTITY_NBT"), "spawn_entity_nbt must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_GAME_MODE"), "player_set_game_mode must be mutating");
        check(mutatingOps.contains("SYNC_OP_LOCAL_PLAYER_DROP_HELD"), "local_player_drop_held must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_USE_BLOCK"), "player_use_block must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_BIOME"), "set_biome must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_SIGN_TEXT"), "set_sign_text must be mutating");
        check(mutatingOps.contains("HC_CHUNK_TICKET"), "chunk_ticket must be mutating");
        check(mutatingOps.contains("HC_ENTITY_PLAY_AMBIENT_SOUND"), "entity_play_ambient_sound must be mutating");
        check(mutatingOps.contains("HC_BLOCK_LID_SET"), "block_lid_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_RESERVE"), "exec_cmd_reserve must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_RELEASE"), "exec_cmd_release must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_TAKE"), "exec_cmd_take must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_CLEAR_SLOT"), "exec_cmd_clear_slot must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_CLEAR_ALL"), "exec_cmd_clear_all must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_SET"), "cmd_suggest_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_CLEAR_SLOT"), "cmd_suggest_clear_slot must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_CLEAR_ALL"), "cmd_suggest_clear_all must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_CLEAR_SERVER"), "cmd_suggest_clear_server must be mutating");
        check(readOnlyOps.contains("HC_MATCH_CRAFTING"), "match_crafting must stay read-only");
        check(readOnlyOps.contains("HC_CONTAINER_NAME"), "container_name must stay read-only");
        check(readOnlyOps.contains("HC_CAMPFIRE_INFO"), "campfire_info must stay read-only");
        check(readOnlyOps.contains("HC_BLOCK_DESTROY_INFO"), "block_destroy_info must stay read-only");
        check(readOnlyOps.contains("HC_SIGN_IS_WAXED"), "sign_is_waxed must stay read-only");
        check(readOnlyOps.contains("HC_TRIAL_SPAWNER_COOLDOWN_TICKS"), "trial_spawner_cooldown_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_DAMAGE_EVENTS"), "client_damage_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_BLOCK_EVENTS"), "client_block_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_ENTITY_EVENTS"), "client_entity_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_SOUND_EVENTS"), "client_sound_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_OPEN_MENU"), "player_open_menu must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_EYE_HEIGHT"), "entity_eye_height must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_STRUCTURES_AT"), "structures_at must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_RESPAWN"), "player_respawn must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_VILLAGER_INFO"), "villager_info must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_VILLAGER_RESTOCK"), "villager_restock must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_EFFECTS_EX"), "entity_effects_ex must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_DROP_TIMER"), "entity_drop_timer must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_BLOCK_STATE"), "entity_block_state must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ZOMBIE_VILLAGER_CONVERTING"), "zombie_villager_converting must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS"), "zombie_villager_conversion_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_POSE_INFO"), "entity_pose_info must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_COPPER_GOLEM_WEATHER_STATE"), "copper_golem_weather_state must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_COPPER_GOLEM_IS_WAXED"), "copper_golem_is_waxed must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_AGE_TICKS"), "entity_age_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ATTR_BASE_VALUE"), "attr_base_value must stay read-only");
        check(WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_ATTR_BASE_VALUE), "attr_base_value routed to attr sync ops");
        check(!WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_ATTR_BASE_VALUE), "attr_base_value not client-only");
        check(mutatingOps.contains("SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES"), "set_entity_hidden_overrides must be mutating");
        check(ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS), "entity_age_ticks routed to common ClientVfx");
        check(!ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS), "entity_age_ticks not client-only");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES), "set_entity_hidden_overrides routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES), "set_entity_hidden_overrides not common");
        check(!typedCalls.isEmpty(), "expected typed rt_host_sync_call_{read,mut} call sites");
        for (TypedSyncCall tc : typedCalls) {
            if ("read".equals(tc.kind())) {
                check(readOnlyOps.contains(tc.opName()),
                    tc.file() + " passes non-read-only opcode " + tc.opName() + " to rt_host_sync_call_read");
            } else {
                check(mutatingOps.contains(tc.opName()),
                    tc.file() + " passes non-mutating opcode " + tc.opName() + " to rt_host_sync_call_mut");
            }
        }

        System.out.println("[SyncOpRegistryTest] PASS (" + checks + " checks, "
            + javaByVal.size() + " sync ops matched Java<->Blood, "
            + readOnlyOps.size() + " read-only / " + mutatingOps.size() + " mutating)");
    }
}
