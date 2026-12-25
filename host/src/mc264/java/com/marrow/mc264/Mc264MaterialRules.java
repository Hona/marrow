package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;

/**
 * Applies composable, multi-mod-safe {@link MaterialRule} (surface rule) additions from
 * {@code data/<ns>/marrow_worldgen/material_rule_additions.json} before level generation starts.
 *
 * <p>Supports {@code "prepend"}, {@code "after_bedrock"}, and {@code "append"} positions on any
 * {@link Registries#MATERIAL_RULE} entry (both {@link SequenceRule} targets such as
 * {@code minecraft:overworld/surface} and {@code minecraft:nether}, and single-rule targets such
 * as {@code minecraft:end}). Entries are gated by optional {@code config_key} /
 * {@code config_default} / {@code invert} and ordered deterministically by
 * {@code (priority ASC, namespace ASC, entryIndex ASC)}.
 *
 * <p>Uses {@code ClassFileHooker} hooks on {@link SequenceRule#compile},
 * {@link SequenceRule#sequence}, {@link MaterialRule.HolderHolder#compile}, and
 * {@code NoiseGeneratorSettings.materialRule()} with zero {@code setAccessible} and zero
 * {@code final}-field mutation.
 */
public final class Mc264MaterialRules {
    /** Canonical server-data path (relative to {@code data/<ns>/}) for material rule additions. */
    public static final String MATERIAL_RULE_ADDITIONS_PATH = "marrow_worldgen/material_rule_additions.json";
    /** Default sort priority when an entry omits {@code priority} (lower runs first). */
    public static final int DEFAULT_PRIORITY = 100;
    /** Maximum entries parsed from a single {@code material_rule_additions.json} file. */
    public static final int MAX_ENTRIES_PER_FILE = 2048;

    private static final int MAX_JSON_DEPTH = 48;
    private static final ResourceKey<MaterialRule> BEDROCK_FLOOR =
        ResourceKey.create(Registries.MATERIAL_RULE, Identifier.withDefaultNamespace("bedrock_floor"));
    private static final ResourceKey<MaterialRule> BEDROCK_ROOF =
        ResourceKey.create(Registries.MATERIAL_RULE, Identifier.withDefaultNamespace("bedrock_roof"));

    /** Insertion position within a target {@link MaterialRule}. */
    public enum Position {
        PREPEND,
        AFTER_BEDROCK,
        APPEND
    }

    /** Summary of material rule additions applied for one {@link RegistryAccess}. */
    public record ApplyResult(int rulesAdded, int targetsModified, int disabled, int skipped) {}

    private record PendingAddition(
        Position position,
        int priority,
        String namespace,
        int entryIndex,
        MaterialRule rule
    ) {}

    private static final Comparator<PendingAddition> ADDITION_ORDER = Comparator
        .comparingInt(PendingAddition::priority)
        .thenComparing(PendingAddition::namespace)
        .thenComparingInt(PendingAddition::entryIndex);

    private record Snapshot(
        IdentityHashMap<SequenceRule, SequenceRule> sequenceOverrides,
        IdentityHashMap<MaterialRule, SequenceRule> nonSequenceOverrides,
        IdentityHashMap<MaterialRule, Holder<MaterialRule>> nonSequenceHolders
    ) {
        boolean isEmpty() {
            return sequenceOverrides.isEmpty() && nonSequenceOverrides.isEmpty();
        }
    }

    private static volatile Snapshot activeSnapshot;
    private static volatile WeakReference<RegistryAccess> lastAppliedAccess = new WeakReference<>(null);

    private Mc264MaterialRules() {}

    /** Clears active {@link MaterialRule} overrides on server stop. */
    public static void reset() {
        activeSnapshot = null;
        lastAppliedAccess = new WeakReference<>(null);
    }

    /**
     * Applies all mounted {@code material_rule_additions.json} files to {@code registries}.
     * Idempotent per {@link RegistryAccess} instance.
     */
    public static ApplyResult apply(
        RegistryAccess registries,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        if (registries == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0);
        }
        activeSnapshot = null;
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;

        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0);
        }
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);

        Registry<MaterialRule> ruleReg = registries.lookup(Registries.MATERIAL_RULE).orElse(null);
        HashMap<Identifier, List<PendingAddition>> byTarget = new HashMap<>();
        int[] counts = new int[3]; // [0]=added, [1]=disabled, [2]=skipped
        DynamicOps<JsonElement> regOps = null;

        for (String ns : namespaces) {
            byte[] bytes = vpack.getResource(true, ns, MATERIAL_RULE_ADDITIONS_PATH);
            if (bytes == null) {
                continue;
            }
            if (ruleReg == null) {
                warn(diag, "WG_MAT_RULE_NO_REG",
                    "data/" + ns + "/" + MATERIAL_RULE_ADDITIONS_PATH + ": MATERIAL_RULE registry unavailable");
                counts[2]++;
                continue;
            }
            if (regOps == null) {
                regOps = RegistryOps.create(JsonOps.INSTANCE, registries);
            }
            parseFile(ns, bytes, ruleReg, regOps, cfg, byTarget, counts, diag);
        }

        if (byTarget.isEmpty() || ruleReg == null) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, counts[1], counts[2]);
        }

        IdentityHashMap<SequenceRule, SequenceRule> seqOverrides = new IdentityHashMap<>();
        IdentityHashMap<MaterialRule, SequenceRule> nonSeqOverrides = new IdentityHashMap<>();
        IdentityHashMap<MaterialRule, Holder<MaterialRule>> nonSeqHolders = new IdentityHashMap<>();

        List<Identifier> targetIds = new ArrayList<>(byTarget.keySet());
        targetIds.sort(Comparator.comparing(Identifier::toString));
        int targetsModified = 0;
        for (Identifier targetId : targetIds) {
            Optional<Holder.Reference<MaterialRule>> holderOpt =
                ruleReg.get(ResourceKey.create(Registries.MATERIAL_RULE, targetId));
            if (holderOpt.isEmpty() || !holderOpt.get().isBound()) {
                continue;
            }
            MaterialRule base = holderOpt.get().value();
            List<PendingAddition> pending = byTarget.get(targetId);
            if (pending == null || pending.isEmpty()) {
                continue;
            }
            SequenceRule merged = buildMergedSequence(base, pending);
            if (base instanceof SequenceRule seq) {
                seqOverrides.put(seq, merged);
            } else {
                nonSeqOverrides.put(base, merged);
                nonSeqHolders.put(base, Holder.direct(merged));
            }
            targetsModified++;
        }

        Snapshot snap = new Snapshot(seqOverrides, nonSeqOverrides, nonSeqHolders);
        activeSnapshot = snap.isEmpty() ? null : snap;
        lastAppliedAccess = new WeakReference<>(registries);

        ApplyResult res = new ApplyResult(counts[0], targetsModified, counts[1], counts[2]);
        if (diag != null && res.rulesAdded() > 0) {
            diag.info("WG_MAT_RULES_APPLIED",
                "Applied material_rule_additions: rules=" + res.rulesAdded()
                    + " targets=" + res.targetsModified()
                    + " disabled=" + res.disabled()
                    + " skipped=" + res.skipped());
        }
        return res;
    }

    /** {@code HEAD_OVERRIDE_REF} hook for {@link SequenceRule#compile(MaterialRuleContext)}. */
    public static RuleEvaluator overrideSequenceCompile(SequenceRule self, MaterialRuleContext ctx) {
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || snap.sequenceOverrides.isEmpty()) {
            return null;
        }
        SequenceRule override = snap.sequenceOverrides.get(self);
        return override != null ? override.compile(ctx) : null;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@link SequenceRule#sequence()}. */
    public static List<MaterialRule> filterSequence(List<MaterialRule> original, SequenceRule self) {
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || snap.sequenceOverrides.isEmpty()) {
            return original;
        }
        SequenceRule override = snap.sequenceOverrides.get(self);
        return override != null ? override.sequence() : original;
    }

    /** {@code HEAD_OVERRIDE_REF} hook for {@link MaterialRule.HolderHolder#compile(MaterialRuleContext)}. */
    public static RuleEvaluator overrideHolderCompile(MaterialRule.HolderHolder self, MaterialRuleContext ctx) {
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || snap.nonSequenceOverrides.isEmpty()) {
            return null;
        }
        Holder<MaterialRule> holder = self.holder();
        if (holder == null || !holder.isBound()) {
            return null;
        }
        SequenceRule override = snap.nonSequenceOverrides.get(holder.value());
        return override != null ? override.compile(ctx) : null;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@code NoiseGeneratorSettings.materialRule()}. */
    public static Holder<MaterialRule> filterSettingsRule(Holder<MaterialRule> original) {
        Snapshot snap = activeSnapshot;
        if (snap == null || original == null || !original.isBound() || snap.nonSequenceHolders.isEmpty()) {
            return original;
        }
        Holder<MaterialRule> override = snap.nonSequenceHolders.get(original.value());
        return override != null ? override : original;
    }

    /** Returns {@code true} when {@code rule} represents a bedrock floor or roof rule. */
    static boolean isBedrockRule(MaterialRule rule) {
        if (rule instanceof MaterialRule.HolderHolder hh) {
            Holder<MaterialRule> h = hh.holder();
            if (h == null) {
                return false;
            }
            if (h.is(BEDROCK_FLOOR) || h.is(BEDROCK_ROOF)) {
                return true;
            }
            return h.isBound() && isDirectBedrockCondition(h.value());
        }
        return isDirectBedrockCondition(rule);
    }

    private static boolean isDirectBedrockCondition(MaterialRule rule) {
        if (rule instanceof ConditionRule cond) {
            MaterialRule then = cond.thenRun();
            if (then instanceof BlockRule br) {
                return br.resultState().is(Blocks.BEDROCK);
            }
        }
        return false;
    }

    private static SequenceRule buildMergedSequence(MaterialRule base, List<PendingAddition> pending) {
        List<MaterialRule> baseList = base instanceof SequenceRule seq ? seq.sequence() : List.of(base);
        ArrayList<PendingAddition> prepends = new ArrayList<>();
        ArrayList<PendingAddition> afterBedrock = new ArrayList<>();
        ArrayList<PendingAddition> appends = new ArrayList<>();
        for (PendingAddition p : pending) {
            switch (p.position()) {
                case PREPEND -> prepends.add(p);
                case AFTER_BEDROCK -> afterBedrock.add(p);
                case APPEND -> appends.add(p);
            }
        }
        prepends.sort(ADDITION_ORDER);
        afterBedrock.sort(ADDITION_ORDER);
        appends.sort(ADDITION_ORDER);

        int bedrockEnd = 0;
        while (bedrockEnd < baseList.size() && isBedrockRule(baseList.get(bedrockEnd))) {
            bedrockEnd++;
        }

        ArrayList<MaterialRule> merged = new ArrayList<>(
            baseList.size() + prepends.size() + afterBedrock.size() + appends.size());
        for (PendingAddition p : prepends) {
            merged.add(p.rule());
        }
        for (int i = 0; i < bedrockEnd; i++) {
            merged.add(baseList.get(i));
        }
        for (PendingAddition p : afterBedrock) {
            merged.add(p.rule());
        }
        for (int i = bedrockEnd; i < baseList.size(); i++) {
            merged.add(baseList.get(i));
        }
        for (PendingAddition p : appends) {
            merged.add(p.rule());
        }
        return new SequenceRule(Collections.unmodifiableList(merged));
    }

    private static void parseFile(
        String ns,
        byte[] bytes,
        Registry<MaterialRule> ruleReg,
        DynamicOps<JsonElement> regOps,
        Mc264WorldgenConfig cfg,
        HashMap<Identifier, List<PendingAddition>> byTarget,
        int[] counts,
        HostDiagRing diag
    ) {
        String src = "data/" + ns + "/" + MATERIAL_RULE_ADDITIONS_PATH;
        JsonElement rootEl;
        try {
            rootEl = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        } catch (JsonParseException e) {
            warn(diag, "WG_MAT_RULE_JSON", src + ": malformed JSON: " + e.getMessage());
            counts[2]++;
            return;
        }
        if (!rootEl.isJsonObject() || exceedsDepth(rootEl, 0)) {
            warn(diag, "WG_MAT_RULE_JSON", src + ": expected root JSON object within depth " + MAX_JSON_DEPTH);
            counts[2]++;
            return;
        }
        JsonObject root = rootEl.getAsJsonObject();
        JsonElement arrEl = root.get("additions");
        if (arrEl == null) {
            arrEl = root.get("entries");
        }
        if (arrEl == null || !arrEl.isJsonArray()) {
            warn(diag, "WG_MAT_RULE_JSON", src + ": missing 'additions' array");
            counts[2]++;
            return;
        }
        JsonArray arr = arrEl.getAsJsonArray();
        if (arr.size() > MAX_ENTRIES_PER_FILE) {
            warn(diag, "WG_MAT_RULE_LIMIT", src + ": exceeds " + MAX_ENTRIES_PER_FILE + " additions");
            counts[2]++;
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_MAT_RULE_INVALID", src + " additions[" + i + "]: expected JSON object");
                counts[2]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                counts[1]++;
                continue;
            }
            boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
            String targetStr = Mc264WorldgenConfig.optStringField(obj, "target");
            Identifier targetId = targetStr != null ? Identifier.tryParse(targetStr) : null;
            if (targetId == null) {
                warn(diag, "WG_MAT_RULE_INVALID", src + " additions[" + i + "]: missing or invalid 'target'");
                counts[2]++;
                continue;
            }
            Optional<Holder.Reference<MaterialRule>> targetOpt =
                ruleReg.get(ResourceKey.create(Registries.MATERIAL_RULE, targetId));
            if (targetOpt.isEmpty() || !targetOpt.get().isBound()) {
                if (!optional) {
                    warn(diag, "WG_MAT_RULE_MISSING",
                        src + " additions[" + i + "]: unknown target material_rule '" + targetId + "'");
                }
                counts[2]++;
                continue;
            }
            String posStr = Mc264WorldgenConfig.optStringField(obj, "position");
            Position pos = parsePosition(posStr);
            if (pos == null) {
                warn(diag, "WG_MAT_RULE_INVALID",
                    src + " additions[" + i + "]: unsupported position '" + posStr + "'");
                counts[2]++;
                continue;
            }
            Integer prio = optInt(obj, "priority", DEFAULT_PRIORITY);
            if (prio == null) {
                warn(diag, "WG_MAT_RULE_INVALID", src + " additions[" + i + "]: 'priority' must be an integer");
                counts[2]++;
                continue;
            }
            JsonElement ruleEl = obj.get("rule");
            if (ruleEl == null || ruleEl.isJsonNull()) {
                warn(diag, "WG_MAT_RULE_INVALID", src + " additions[" + i + "]: missing 'rule'");
                counts[2]++;
                continue;
            }
            MaterialRule rule = decodeRule(ruleEl, ruleReg, regOps, src, i, optional, diag);
            if (rule == null) {
                counts[2]++;
                continue;
            }
            if (rule == targetOpt.get().value()
                || (rule instanceof MaterialRule.HolderHolder hh && hh.holder().is(targetOpt.get().key()))) {
                warn(diag, "WG_MAT_RULE_CYCLE",
                    src + " additions[" + i + "]: rule cannot target itself ('" + targetId + "')");
                counts[2]++;
                continue;
            }
            byTarget.computeIfAbsent(targetId, _ -> new ArrayList<>())
                .add(new PendingAddition(pos, prio.intValue(), ns, i, rule));
            counts[0]++;
        }
    }

    private static MaterialRule decodeRule(
        JsonElement ruleEl,
        Registry<MaterialRule> ruleReg,
        DynamicOps<JsonElement> regOps,
        String src,
        int idx,
        boolean optional,
        HostDiagRing diag
    ) {
        if (ruleEl.isJsonPrimitive() && ruleEl.getAsJsonPrimitive().isString()) {
            String idStr = ruleEl.getAsString();
            Identifier id = Identifier.tryParse(idStr);
            if (id == null) {
                warn(diag, "WG_MAT_RULE_INVALID", src + " additions[" + idx + "]: invalid rule id '" + idStr + "'");
                return null;
            }
            Optional<Holder.Reference<MaterialRule>> ref =
                ruleReg.get(ResourceKey.create(Registries.MATERIAL_RULE, id));
            if (ref.isEmpty() || !ref.get().isBound()) {
                if (!optional) {
                    warn(diag, "WG_MAT_RULE_MISSING",
                        src + " additions[" + idx + "]: unknown material_rule '" + id + "'");
                }
                return null;
            }
            return new MaterialRule.HolderHolder(ref.get());
        }
        if (!ruleEl.isJsonObject()) {
            warn(diag, "WG_MAT_RULE_INVALID",
                src + " additions[" + idx + "]: 'rule' must be a registry ID string or JSON object");
            return null;
        }
        DataResult<MaterialRule> parsed = MaterialRule.DIRECT_CODEC.parse(regOps, ruleEl);
        Optional<MaterialRule> res = parsed.result();
        if (res.isEmpty()) {
            String err = parsed.error().map(DataResult.Error::message).orElse("decode failed");
            warn(diag, "WG_MAT_RULE_DECODE", src + " additions[" + idx + "]: " + err);
            return null;
        }
        return res.get();
    }

    private static Position parsePosition(String s) {
        if (s == null || s.isEmpty()) {
            return Position.PREPEND;
        }
        return switch (s) {
            case "prepend" -> Position.PREPEND;
            case "after_bedrock" -> Position.AFTER_BEDROCK;
            case "append" -> Position.APPEND;
            default -> null;
        };
    }

    private static Integer optInt(JsonObject obj, String key, int def) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return Integer.valueOf(def);
        }
        if (!el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber()) {
            return null;
        }
        try {
            double d = p.getAsDouble();
            if (!Double.isFinite(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE || Math.rint(d) != d) {
                return null;
            }
            return Integer.valueOf((int) d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean exceedsDepth(JsonElement el, int depth) {
        if (depth > MAX_JSON_DEPTH) {
            return true;
        }
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (exceedsDepth(e.getValue(), depth + 1)) {
                    return true;
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                if (exceedsDepth(child, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void warn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }
}