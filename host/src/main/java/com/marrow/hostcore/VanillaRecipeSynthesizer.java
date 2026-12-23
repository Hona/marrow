package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Translates stateless custom-serializer crafting-grid recipe JSON files into
 * standard vanilla {@code minecraft:crafting_shaped} or
 * {@code minecraft:crafting_shapeless} JSON for Minecraft 1.21.1 and 26.1.2.
 *
 * <p>Serializers that transfer input state during assembly, return modified
 * crafting remainders, or match input data components cannot be represented as
 * fixed vanilla crafting outputs without item loss or wrong-item matching, so
 * they return {@code null} until runtime craft hooks exist. Machine processing
 * recipes, unsatisfied loader conditions, unexpressible ingredients, custom or
 * incompatible output components, and invalid structure also return
 * {@code null} without throwing.
 */
public final class VanillaRecipeSynthesizer {
    private static final int MAX_PATH_CHARS = 4096;
    private static final int MAX_RECIPE_BYTES = 1024 * 1024;
    private static final int MAX_JSON_DEPTH = 128;
    private static final int MAX_CONDITION_DEPTH = 16;
    private static final int MAX_INGREDIENT_DEPTH = 32;
    private static final int MAX_ATOMS_PER_INGREDIENT = 1024;
    private static final int MAX_RESOURCE_ID_CHARS = 256;
    private static final int MAX_PATTERN_DIM = 3;
    private static final int MAX_SHAPELESS_INGREDIENTS = 9;
    private static final int MAX_RESULT_COUNT = 99;
    private static final int MAX_EXACT_FLOAT_INT = 1 << 24;

    private static final int COND_UNKNOWN = -1;
    private static final int COND_FALSE = 0;
    private static final int COND_TRUE = 1;

    private static final int NBT_KIND_NONE = 0;
    private static final int NBT_KIND_STR = 1;
    private static final int NBT_KIND_BOOL = 2;
    private static final int NBT_KIND_INT = 3;
    private static final int NBT_KIND_LONG = 4;
    private static final int NBT_KIND_DOUBLE = 5;
    private static final int NBT_KIND_OBJ = 6;

    private static final String NS_MINECRAFT = "minecraft";
    private static final String ITEM_AIR = "minecraft:air";
    private static final String TYPE_CRAFTING_SHAPED = "minecraft:crafting_shaped";
    private static final String TYPE_CRAFTING_SHAPELESS = "minecraft:crafting_shapeless";

    private static final String COMP_CUSTOM_MODEL_DATA = "minecraft:custom_model_data";
    private static final String COMP_CUSTOM_DATA = "minecraft:custom_data";
    private static final String COMP_GLINT_OVERRIDE = "minecraft:enchantment_glint_override";
    private static final String COMP_RARITY = "minecraft:rarity";
    private static final String COMP_REPAIR_COST = "minecraft:repair_cost";
    private static final String COMP_UNBREAKABLE = "minecraft:unbreakable";
    private static final String COMP_CUSTOM_NAME = "minecraft:custom_name";
    private static final String COMP_ITEM_NAME = "minecraft:item_name";

    private static final Set<String> VALID_CATEGORIES = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList("building", "redstone", "equipment", "misc"))
    );

    private static final Set<String> BLOCKED_NAMESPACES = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList("neoforge", "forge", "curios", "fabric", "quilt"))
    );

    private static final Set<String> SUPPORTED_LOADED_MODS = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList("minecraft", "marrow"))
    );

    private VanillaRecipeSynthesizer() {
    }

    /**
     * Attempts to synthesize a vanilla crafting recipe JSON payload from a
     * custom-serializer recipe file.
     *
     * @param path      pack-relative entry path (for example
     *                  {@code data/examplemod/recipe/drill.json})
     * @param rawJson   raw UTF-8 recipe JSON bytes
     * @param mcVersion target Minecraft version code from {@link HostAbi}
     * @return UTF-8 bytes of a valid {@code minecraft:crafting_shaped} or
     *         {@code minecraft:crafting_shapeless} recipe, or {@code null} if
     *         unsupported or rejected
     */
    public static byte[] trySynthesizeVanilla(String path, byte[] rawJson, int mcVersion) {
        if (!isModernRecipeVersion(mcVersion) || !isRecipePath(path)) {
            return null;
        }
        if (rawJson == null || rawJson.length == 0 || rawJson.length > MAX_RECIPE_BYTES) {
            return null;
        }
        String text = decodeStrictUtf8(rawJson);
        if (text == null) {
            return null;
        }
        JsonVal parsed = parseStrictJson(text);
        if (!(parsed instanceof JsonObj)) {
            return null;
        }
        JsonObj root = (JsonObj) parsed;
        if (!evaluateRootConditions(root)) {
            return null;
        }
        // A custom crafting serializer may transfer runtime state, return custom remainders, or
        // match components. Nothing in the JSON says it does not, so no type becomes a fixed
        // recipe: that would lose items or accept the wrong ones.
        return null;
    }

    private static boolean isModernRecipeVersion(int mcVersion) {
        return mcVersion >= HostAbi.MC_1_21_1;
    }

    static boolean isRecipePath(String path) {
        if (path == null || path.isEmpty() || path.length() > MAX_PATH_CHARS) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == '\\') {
                return false;
            }
        }
        if (path.indexOf("..") >= 0 || path.indexOf("//") >= 0) {
            return false;
        }
        String rel;
        if (path.startsWith("data/")) {
            int sep = path.indexOf('/', 5);
            if (sep <= 5 || sep + 1 >= path.length()) {
                return false;
            }
            String ns = path.substring(5, sep);
            if (!isValidNamespace(ns) || BLOCKED_NAMESPACES.contains(ns)) {
                return false;
            }
            rel = path.substring(sep + 1);
        } else {
            rel = path;
        }
        if (!rel.endsWith(".json")) {
            return false;
        }
        String prefix;
        if (rel.startsWith("recipe/")) {
            prefix = "recipe/";
        } else if (rel.startsWith("recipes/")) {
            prefix = "recipes/";
        } else {
            return false;
        }
        int stemStart = prefix.length();
        int stemEnd = rel.length() - 5;
        if (stemEnd <= stemStart) {
            return false;
        }
        int lastSlash = rel.lastIndexOf('/', stemEnd - 1);
        return lastSlash < stemEnd - 1;
    }

    static boolean evaluateRootConditions(JsonObj root) {
        if (root == null) {
            return false;
        }
        for (Map.Entry<String, JsonVal> e : root.fields.entrySet()) {
            String k = e.getKey();
            if ("neoforge:conditions".equals(k) || "forge:conditions".equals(k)) {
                if (evalConditionList(e.getValue(), 0) != COND_TRUE) {
                    return false;
                }
            } else if ("fabric:load_conditions".equals(k) || "quilt:load_conditions".equals(k)) {
                return false;
            } else if (isLoaderPrefixedKey(k)) {
                // Unknown top-level loader key (e.g. a future condition or codec directive).
                return false;
            }
        }
        return true;
    }

    private static int evalConditionList(JsonVal val, int depth) {
        if (depth > MAX_CONDITION_DEPTH || !(val instanceof JsonArr)) {
            return COND_UNKNOWN;
        }
        JsonArr arr = (JsonArr) val;
        boolean sawUnknown = false;
        for (int i = 0; i < arr.items.size(); i++) {
            int r = evalCondition(arr.items.get(i), depth + 1);
            if (r == COND_FALSE) {
                return COND_FALSE;
            }
            if (r == COND_UNKNOWN) {
                sawUnknown = true;
            }
        }
        return sawUnknown ? COND_UNKNOWN : COND_TRUE;
    }

    private static int evalCondition(JsonVal val, int depth) {
        if (depth > MAX_CONDITION_DEPTH || !(val instanceof JsonObj)) {
            return COND_UNKNOWN;
        }
        JsonObj obj = (JsonObj) val;
        String type = normalizeResourceId(obj.getString("type"));
        if (type == null) {
            return COND_UNKNOWN;
        }
        if ("neoforge:true".equals(type) || "forge:true".equals(type)) {
            return COND_TRUE;
        }
        if ("neoforge:false".equals(type) || "forge:false".equals(type)) {
            return COND_FALSE;
        }
        if ("neoforge:mod_loaded".equals(type) || "forge:mod_loaded".equals(type)) {
            String modid = obj.getString("modid");
            if (modid == null || modid.isEmpty() || !isValidNamespace(modid)) {
                return COND_FALSE;
            }
            return SUPPORTED_LOADED_MODS.contains(modid) ? COND_TRUE : COND_FALSE;
        }
        if ("neoforge:not".equals(type) || "forge:not".equals(type)) {
            int inner = evalCondition(obj.get("value"), depth + 1);
            if (inner == COND_TRUE) {
                return COND_FALSE;
            }
            if (inner == COND_FALSE) {
                return COND_TRUE;
            }
            return COND_UNKNOWN;
        }
        if ("neoforge:and".equals(type) || "forge:and".equals(type)) {
            return evalConditionList(obj.get("values"), depth + 1);
        }
        if ("neoforge:or".equals(type) || "forge:or".equals(type)) {
            JsonVal valuesVal = obj.get("values");
            if (!(valuesVal instanceof JsonArr)) {
                return COND_UNKNOWN;
            }
            JsonArr arr = (JsonArr) valuesVal;
            boolean sawUnknown = false;
            for (int i = 0; i < arr.items.size(); i++) {
                int r = evalCondition(arr.items.get(i), depth + 1);
                if (r == COND_TRUE) {
                    return COND_TRUE;
                }
                if (r == COND_UNKNOWN) {
                    sawUnknown = true;
                }
            }
            return sawUnknown ? COND_UNKNOWN : COND_FALSE;
        }
        // neoforge:tag_empty, a mod's own condition types, and other runtime
        // conditions cannot be proved statically without a live tag/version index.
        return COND_UNKNOWN;
    }

    static JsonObj synthesizeShaped(JsonObj root, boolean inlineIngredients) {
        if (root == null) {
            return null;
        }
        JsonVal patVal = root.get("pattern");
        JsonVal keyVal = root.get("key");
        if (!(patVal instanceof JsonArr) || !(keyVal instanceof JsonObj)) {
            return null;
        }
        JsonArr patArr = (JsonArr) patVal;
        int rows = patArr.items.size();
        if (rows < 1 || rows > MAX_PATTERN_DIM) {
            return null;
        }
        int width = -1;
        Set<Character> usedSymbols = new LinkedHashSet<Character>();
        JsonArr outPattern = new JsonArr();
        for (int r = 0; r < rows; r++) {
            JsonVal rowVal = patArr.items.get(r);
            if (!(rowVal instanceof JsonStr)) {
                return null;
            }
            String row = ((JsonStr) rowVal).value;
            int len = row.length();
            if (len < 1 || len > MAX_PATTERN_DIM) {
                return null;
            }
            if (width < 0) {
                width = len;
            } else if (len != width) {
                return null;
            }
            for (int c = 0; c < len; c++) {
                char ch = row.charAt(c);
                if (ch < 0x20 || Character.isSurrogate(ch)) {
                    return null;
                }
                if (ch != ' ') {
                    usedSymbols.add(Character.valueOf(ch));
                }
            }
            outPattern.add(new JsonStr(row));
        }
        if (usedSymbols.isEmpty()) {
            return null;
        }

        JsonObj keyObj = (JsonObj) keyVal;
        if (keyObj.fields.size() != usedSymbols.size()) {
            return null;
        }
        JsonObj outKey = new JsonObj();
        for (Map.Entry<String, JsonVal> e : keyObj.fields.entrySet()) {
            String symStr = e.getKey();
            if (symStr.length() != 1) {
                return null;
            }
            char sym = symStr.charAt(0);
            if (sym == ' ' || sym < 0x20 || Character.isSurrogate(sym)) {
                return null;
            }
            if (!usedSymbols.contains(Character.valueOf(sym))) {
                return null;
            }
            List<IngredientAtom> atoms = resolveIngredient(e.getValue(), false, 0);
            JsonVal encoded = encodeIngredient(atoms, inlineIngredients);
            if (encoded == null) {
                return null;
            }
            outKey.put(symStr, encoded);
        }

        JsonObj outResult = parseAndEncodeResult(root.get("result"), true, inlineIngredients);
        if (outResult == null) {
            return null;
        }
        String category = parseCategory(root);
        if (category == null) {
            return null;
        }
        JsonVal groupVal = root.get("group");
        String group = null;
        if (groupVal != null) {
            if (!(groupVal instanceof JsonStr)) {
                return null;
            }
            String g = ((JsonStr) groupVal).value;
            if (!g.isEmpty()) {
                group = g;
            }
        }
        JsonVal notifVal = root.get("show_notification");
        Boolean showNotification = null;
        if (notifVal != null) {
            if (!(notifVal instanceof JsonBool)) {
                return null;
            }
            showNotification = Boolean.valueOf(((JsonBool) notifVal).value);
        }

        JsonObj out = new JsonObj();
        out.put("type", new JsonStr(TYPE_CRAFTING_SHAPED));
        out.put("category", new JsonStr(category));
        if (group != null) {
            out.put("group", new JsonStr(group));
        }
        out.put("key", outKey);
        out.put("pattern", outPattern);
        out.put("result", outResult);
        if (showNotification != null) {
            out.put("show_notification", showNotification.booleanValue() ? JsonBool.TRUE : JsonBool.FALSE);
        }
        return out;
    }

    static JsonObj synthesizeShapeless(JsonObj root, boolean inlineIngredients) {
        if (root == null) {
            return null;
        }
        JsonVal ingVal = root.get("ingredients");
        if (!(ingVal instanceof JsonArr)) {
            return null;
        }
        JsonArr ingArr = (JsonArr) ingVal;
        int count = ingArr.items.size();
        if (count < 1 || count > MAX_SHAPELESS_INGREDIENTS) {
            return null;
        }
        JsonArr outIngredients = new JsonArr();
        for (int i = 0; i < count; i++) {
            List<IngredientAtom> atoms = resolveIngredient(ingArr.items.get(i), false, 0);
            JsonVal encoded = encodeIngredient(atoms, inlineIngredients);
            if (encoded == null) {
                return null;
            }
            outIngredients.add(encoded);
        }
        JsonObj outResult = parseAndEncodeResult(root.get("result"), true, inlineIngredients);
        if (outResult == null) {
            return null;
        }
        String category = parseCategory(root);
        if (category == null) {
            return null;
        }
        String group = parseOptionalGroup(root);
        if (group == null && root.fields.containsKey("group")) {
            JsonVal gv = root.get("group");
            if (!(gv instanceof JsonStr)) {
                return null;
            }
        }
        return buildShapeless(category, group, outIngredients, outResult);
    }

    private static JsonObj buildShapeless(String category, String group, JsonArr ingredients, JsonObj result) {
        JsonObj out = new JsonObj();
        out.put("type", new JsonStr(TYPE_CRAFTING_SHAPELESS));
        out.put("category", new JsonStr(category));
        if (group != null) {
            out.put("group", new JsonStr(group));
        }
        out.put("ingredients", ingredients);
        out.put("result", result);
        return out;
    }

    private static String parseCategory(JsonObj root) {
        JsonVal val = root.get("category");
        if (val == null) {
            return "misc";
        }
        if (!(val instanceof JsonStr)) {
            return null;
        }
        String cat = ((JsonStr) val).value;
        return VALID_CATEGORIES.contains(cat) ? cat : null;
    }

    private static String parseOptionalGroup(JsonObj root) {
        JsonVal val = root.get("group");
        if (val == null || !(val instanceof JsonStr)) {
            return null;
        }
        String g = ((JsonStr) val).value;
        return g.isEmpty() ? null : g;
    }

    static JsonObj parseAndEncodeResult(JsonVal val, boolean allowString, boolean inlineIngredients) {
        if (val == null) {
            return null;
        }
        if (val instanceof JsonStr) {
            if (!allowString) {
                return null;
            }
            String id = normalizeResourceId(((JsonStr) val).value);
            if (!isAllowedItemId(id)) {
                return null;
            }
            return encodeResultObject(id, 1, null, inlineIngredients);
        }
        if (!(val instanceof JsonObj)) {
            return null;
        }
        JsonObj obj = (JsonObj) val;
        if (obj.fields.containsKey("item") && obj.fields.containsKey("id")) {
            return null;
        }
        String rawId = obj.getString("id");
        if (rawId == null) {
            return null;
        }
        String id = normalizeResourceId(rawId);
        if (!isAllowedItemId(id)) {
            return null;
        }
        int count = 1;
        JsonVal countVal = obj.get("count");
        if (countVal != null) {
            count = parseStrictInt(countVal, 1, MAX_RESULT_COUNT);
            if (count < 0) {
                return null;
            }
        }
        JsonObj components = null;
        if (obj.fields.containsKey("components")) {
            JsonVal compVal = obj.get("components");
            if (!(compVal instanceof JsonObj)) {
                return null;
            }
            JsonObj compObj = (JsonObj) compVal;
            if (!compObj.fields.isEmpty()) {
                components = normalizeVanillaComponentPatch(compObj, inlineIngredients);
                if (components == null) {
                    return null;
                }
            }
        }
        for (String k : obj.fields.keySet()) {
            if (!"id".equals(k) && !"count".equals(k) && !"components".equals(k)) {
                return null;
            }
        }
        return encodeResultObject(id, count, components, inlineIngredients);
    }

    private static JsonObj encodeResultObject(String id, int count, JsonObj components, boolean inlineIngredients) {
        JsonObj out = new JsonObj();
        if (components != null && !components.fields.isEmpty()) {
            out.put("components", components);
        }
        if (!inlineIngredients || count != 1) {
            out.put("count", new JsonNum(Integer.toString(count)));
        }
        out.put("id", new JsonStr(id));
        return out;
    }

    /**
     * Validates and converts a vanilla result {@code DataComponentPatch} for the
     * target Minecraft version (1.21.1 when {@code isMc26} is {@code false},
     * 26.1.2 when {@code true}). Only components whose exact codec shape is
     * verified for the target version are accepted; unknown, removed, or
     * non-convertible entries (including {@code !} removals) return {@code null}.
     */
    static JsonObj normalizeVanillaComponentPatch(JsonObj compObj, boolean isMc26) {
        if (compObj == null) {
            return null;
        }
        JsonObj out = new JsonObj();
        for (Map.Entry<String, JsonVal> e : compObj.fields.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isEmpty() || key.charAt(0) == '!') {
                return null;
            }
            String norm = normalizeResourceId(key);
            if (norm == null || isNonMinecraftNamespaced(norm) || out.fields.containsKey(norm)) {
                return null;
            }
            JsonVal val = e.getValue();
            if (val == null || val instanceof JsonNull) {
                return null;
            }
            JsonVal converted = normalizeComponentValue(norm, val, isMc26);
            if (converted == null) {
                return null;
            }
            out.put(norm, converted);
        }
        return out;
    }

    private static JsonVal normalizeComponentValue(String normId, JsonVal val, boolean isMc26) {
        if (COMP_CUSTOM_MODEL_DATA.equals(normId)) {
            return normalizeCustomModelData(val, isMc26);
        }
        if (COMP_GLINT_OVERRIDE.equals(normId)) {
            return (val instanceof JsonBool) ? val : null;
        }
        if (COMP_RARITY.equals(normId)) {
            if (!(val instanceof JsonStr)) {
                return null;
            }
            String r = ((JsonStr) val).value;
            return ("common".equals(r) || "uncommon".equals(r) || "rare".equals(r) || "epic".equals(r)) ? val : null;
        }
        if (COMP_REPAIR_COST.equals(normId)) {
            Integer v = parseSignedInt32(val);
            return (v != null && v.intValue() >= 0) ? new JsonNum(Integer.toString(v.intValue())) : null;
        }
        if (COMP_UNBREAKABLE.equals(normId)) {
            if (!(val instanceof JsonObj)) {
                return null;
            }
            JsonObj obj = (JsonObj) val;
            if (obj.fields.isEmpty()) {
                return new JsonObj();
            }
            // 26.1.2 encodes unbreakable with Unit.CODEC (empty object only).
            if (!isMc26 && obj.fields.size() == 1 && obj.get("show_in_tooltip") instanceof JsonBool) {
                JsonObj copy = new JsonObj();
                copy.put("show_in_tooltip", obj.get("show_in_tooltip"));
                return copy;
            }
            return null;
        }
        if (COMP_CUSTOM_NAME.equals(normId) || COMP_ITEM_NAME.equals(normId)) {
            // 1.21.1 uses ComponentSerialization.FLAT_CODEC (JSON string inside a string),
            // whereas 26.1.2 uses inline ComponentSerialization.CODEC.
            if (isMc26 || !(val instanceof JsonStr)) {
                return null;
            }
            JsonVal inner = parseStrictJson(((JsonStr) val).value);
            return (inner instanceof JsonStr) ? val : null;
        }
        if (COMP_CUSTOM_DATA.equals(normId)) {
            if (!(val instanceof JsonObj) || containsLoaderPrefixedKey(val, normId, 0)) {
                return null;
            }
            return isSafeNbtCompound((JsonObj) val, 0) ? val : null;
        }
        return null;
    }

    private static JsonVal normalizeCustomModelData(JsonVal val, boolean isMc26) {
        if (!isMc26) {
            Integer v = parseSignedInt32(val);
            return v != null ? new JsonNum(Integer.toString(v.intValue())) : null;
        }
        if (val instanceof JsonNum) {
            Integer v = parseSignedInt32(val);
            if (v == null) {
                return null;
            }
            int iv = v.intValue();
            if (iv < -MAX_EXACT_FLOAT_INT || iv > MAX_EXACT_FLOAT_INT) {
                return null;
            }
            JsonArr floats = new JsonArr();
            floats.add(new JsonNum(Integer.toString(iv)));
            JsonObj out = new JsonObj();
            out.put("floats", floats);
            return out;
        }
        if (!(val instanceof JsonObj)) {
            return null;
        }
        JsonObj obj = (JsonObj) val;
        JsonObj out = new JsonObj();
        for (Map.Entry<String, JsonVal> e : obj.fields.entrySet()) {
            String field = e.getKey();
            JsonVal fv = e.getValue();
            if (!(fv instanceof JsonArr)) {
                return null;
            }
            JsonArr src = (JsonArr) fv;
            JsonArr dst = new JsonArr();
            if ("floats".equals(field)) {
                for (int i = 0; i < src.items.size(); i++) {
                    String raw = parseFiniteFloatRaw(src.items.get(i));
                    if (raw == null) {
                        return null;
                    }
                    dst.add(new JsonNum(raw));
                }
            } else if ("flags".equals(field)) {
                for (int i = 0; i < src.items.size(); i++) {
                    JsonVal item = src.items.get(i);
                    if (!(item instanceof JsonBool)) {
                        return null;
                    }
                    dst.add(item);
                }
            } else if ("strings".equals(field)) {
                for (int i = 0; i < src.items.size(); i++) {
                    JsonVal item = src.items.get(i);
                    if (!(item instanceof JsonStr)) {
                        return null;
                    }
                    dst.add(item);
                }
            } else if ("colors".equals(field)) {
                for (int i = 0; i < src.items.size(); i++) {
                    Integer c = parseSignedInt32(src.items.get(i));
                    if (c == null) {
                        return null;
                    }
                    dst.add(new JsonNum(Integer.toString(c.intValue())));
                }
            } else {
                return null;
            }
            out.put(field, dst);
        }
        return out;
    }

    private static boolean isSafeNbtCompound(JsonObj obj, int depth) {
        if (depth > MAX_JSON_DEPTH) {
            return false;
        }
        for (JsonVal v : obj.fields.values()) {
            if (!isSafeNbtValue(v, depth + 1)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeNbtValue(JsonVal v, int depth) {
        if (v == null || v instanceof JsonNull || depth > MAX_JSON_DEPTH) {
            return false;
        }
        if (v instanceof JsonStr || v instanceof JsonBool) {
            return true;
        }
        if (v instanceof JsonNum) {
            return isFiniteDouble(((JsonNum) v).raw);
        }
        if (v instanceof JsonObj) {
            return isSafeNbtCompound((JsonObj) v, depth);
        }
        if (v instanceof JsonArr) {
            JsonArr arr = (JsonArr) v;
            int elemKind = NBT_KIND_NONE;
            for (int i = 0; i < arr.items.size(); i++) {
                JsonVal item = arr.items.get(i);
                int k = classifyNbtArrayElement(item, depth + 1);
                if (k == NBT_KIND_NONE) {
                    return false;
                }
                if (elemKind == NBT_KIND_NONE) {
                    elemKind = k;
                } else if (elemKind != k) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static int classifyNbtArrayElement(JsonVal v, int depth) {
        if (v == null || v instanceof JsonNull || v instanceof JsonArr || depth > MAX_JSON_DEPTH) {
            return NBT_KIND_NONE;
        }
        if (v instanceof JsonStr) {
            return NBT_KIND_STR;
        }
        if (v instanceof JsonBool) {
            return NBT_KIND_BOOL;
        }
        if (v instanceof JsonObj) {
            return isSafeNbtCompound((JsonObj) v, depth) ? NBT_KIND_OBJ : NBT_KIND_NONE;
        }
        if (v instanceof JsonNum) {
            String raw = ((JsonNum) v).raw;
            if (!isFiniteDouble(raw)) {
                return NBT_KIND_NONE;
            }
            if (parseSignedInt32(v) != null) {
                return NBT_KIND_INT;
            }
            if (isSignedInt64(raw)) {
                return NBT_KIND_LONG;
            }
            return NBT_KIND_DOUBLE;
        }
        return NBT_KIND_NONE;
    }

    private static Integer parseSignedInt32(JsonVal val) {
        if (!(val instanceof JsonNum)) {
            return null;
        }
        String raw = ((JsonNum) val).raw;
        if (raw.isEmpty() || raw.length() > 11 || "-0".equals(raw)) {
            return null;
        }
        int start = raw.charAt(0) == '-' ? 1 : 0;
        if (start >= raw.length()) {
            return null;
        }
        for (int i = start; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        long parsed = Long.parseLong(raw);
        if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
            return null;
        }
        return Integer.valueOf((int) parsed);
    }

    private static boolean isSignedInt64(String raw) {
        if (raw.isEmpty() || raw.length() > 20 || "-0".equals(raw)) {
            return false;
        }
        int start = raw.charAt(0) == '-' ? 1 : 0;
        if (start >= raw.length()) {
            return false;
        }
        for (int i = start; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        try {
            Long.parseLong(raw);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String parseFiniteFloatRaw(JsonVal val) {
        if (!(val instanceof JsonNum)) {
            return null;
        }
        String raw = ((JsonNum) val).raw;
        if (raw.isEmpty() || raw.length() > 64) {
            return null;
        }
        try {
            float f = Float.parseFloat(raw);
            if (Float.isNaN(f) || Float.isInfinite(f)) {
                return null;
            }
            return raw;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isFiniteDouble(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 64) {
            return false;
        }
        try {
            double d = Double.parseDouble(raw);
            return !Double.isNaN(d) && !Double.isInfinite(d);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static List<IngredientAtom> resolveIngredient(JsonVal val, boolean allowNestedArray, int depth) {
        if (val == null || depth > MAX_INGREDIENT_DEPTH) {
            return null;
        }
        if (val instanceof JsonStr) {
            IngredientAtom atom = parseInlineAtom(((JsonStr) val).value);
            return atom == null ? null : Collections.singletonList(atom);
        }
        if (val instanceof JsonArr) {
            JsonArr arr = (JsonArr) val;
            if (arr.items.isEmpty() || arr.items.size() > MAX_ATOMS_PER_INGREDIENT) {
                return null;
            }
            LinkedHashSet<IngredientAtom> out = new LinkedHashSet<IngredientAtom>();
            for (int i = 0; i < arr.items.size(); i++) {
                JsonVal el = arr.items.get(i);
                if (!allowNestedArray && el instanceof JsonArr) {
                    return null;
                }
                List<IngredientAtom> sub = resolveIngredient(el, allowNestedArray, depth + 1);
                if (sub == null || sub.isEmpty()) {
                    return null;
                }
                out.addAll(sub);
                if (out.size() > MAX_ATOMS_PER_INGREDIENT) {
                    return null;
                }
            }
            return out.isEmpty() ? null : new ArrayList<IngredientAtom>(out);
        }
        if (val instanceof JsonObj) {
            JsonObj obj = (JsonObj) val;
            if (obj.fields.isEmpty()) {
                return null;
            }
            if (obj.fields.containsKey("type")) {
                return resolveCustomIngredient(obj, depth + 1);
            }
            if (obj.fields.size() != 1) {
                return null;
            }
            JsonVal itemVal = obj.get("item");
            if (itemVal != null) {
                if (!(itemVal instanceof JsonStr)) {
                    return null;
                }
                String id = normalizeResourceId(((JsonStr) itemVal).value);
                return isAllowedItemId(id) ? Collections.singletonList(IngredientAtom.item(id)) : null;
            }
            JsonVal tagVal = obj.get("tag");
            if (tagVal != null) {
                if (!(tagVal instanceof JsonStr)) {
                    return null;
                }
                String id = normalizeResourceId(((JsonStr) tagVal).value);
                return isAllowedTagId(id) ? Collections.singletonList(IngredientAtom.tag(id)) : null;
            }
            return null;
        }
        return null;
    }

    private static List<IngredientAtom> resolveCustomIngredient(JsonObj obj, int depth) {
        if (depth > MAX_INGREDIENT_DEPTH) {
            return null;
        }
        String type = normalizeResourceId(obj.getString("type"));
        if (type == null) {
            return null;
        }
        if ("neoforge:compound".equals(type) || "forge:compound".equals(type)) {
            if (obj.fields.size() != 2) {
                return null;
            }
            JsonVal childrenVal = obj.get("children");
            if (childrenVal == null) {
                childrenVal = obj.get("ingredients");
            }
            if (!(childrenVal instanceof JsonArr)) {
                return null;
            }
            return resolveIngredient(childrenVal, true, depth + 1);
        }
        if ("neoforge:difference".equals(type) || "forge:difference".equals(type)) {
            if (obj.fields.size() != 3 || !obj.fields.containsKey("base") || !obj.fields.containsKey("subtracted")) {
                return null;
            }
            List<IngredientAtom> base = resolveIngredient(obj.get("base"), true, depth + 1);
            List<IngredientAtom> subtracted = resolveIngredient(obj.get("subtracted"), true, depth + 1);
            if (!isItemOnlyNonEmpty(base) || !isItemOnlyNonEmpty(subtracted)) {
                // Set difference involving tags cannot be expanded without a live tag index.
                return null;
            }
            Set<IngredientAtom> subSet = new HashSet<IngredientAtom>(subtracted);
            List<IngredientAtom> remaining = new ArrayList<IngredientAtom>();
            for (int i = 0; i < base.size(); i++) {
                IngredientAtom a = base.get(i);
                if (!subSet.contains(a)) {
                    remaining.add(a);
                }
            }
            return remaining.isEmpty() ? null : remaining;
        }
        if ("neoforge:intersection".equals(type) || "forge:intersection".equals(type)) {
            if (obj.fields.size() != 2 || !(obj.get("children") instanceof JsonArr)) {
                return null;
            }
            JsonArr children = (JsonArr) obj.get("children");
            if (children.items.isEmpty()) {
                return null;
            }
            List<IngredientAtom> first = resolveIngredient(children.items.get(0), true, depth + 1);
            if (!isItemOnlyNonEmpty(first)) {
                return null;
            }
            LinkedHashSet<IngredientAtom> common = new LinkedHashSet<IngredientAtom>(first);
            for (int i = 1; i < children.items.size(); i++) {
                List<IngredientAtom> next = resolveIngredient(children.items.get(i), true, depth + 1);
                if (!isItemOnlyNonEmpty(next)) {
                    return null;
                }
                common.retainAll(next);
                if (common.isEmpty()) {
                    return null;
                }
            }
            return new ArrayList<IngredientAtom>(common);
        }
        // neoforge:tag_empty, component-matching ingredients, and mod custom
        // ingredients cannot be faithfully encoded in vanilla Ingredient JSON.
        return null;
    }

    private static boolean isItemOnlyNonEmpty(List<IngredientAtom> atoms) {
        if (atoms == null || atoms.isEmpty()) {
            return false;
        }
        for (int i = 0; i < atoms.size(); i++) {
            if (atoms.get(i).isTag) {
                return false;
            }
        }
        return true;
    }

    private static IngredientAtom parseInlineAtom(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (raw.charAt(0) == '#') {
            String id = normalizeResourceId(raw.substring(1));
            return isAllowedTagId(id) ? IngredientAtom.tag(id) : null;
        }
        String id = normalizeResourceId(raw);
        return isAllowedItemId(id) ? IngredientAtom.item(id) : null;
    }

    private static JsonVal encodeIngredient(List<IngredientAtom> atoms, boolean inlineIngredients) {
        if (atoms == null || atoms.isEmpty()) {
            return null;
        }
        if (inlineIngredients) {
            if (atoms.size() == 1) {
                IngredientAtom a = atoms.get(0);
                return new JsonStr(a.isTag ? ("#" + a.id) : a.id);
            }
            // In 26.1.2 Ingredient uses HolderSetCodec: arrays may hold only item IDs, never #tags.
            JsonArr arr = new JsonArr();
            for (int i = 0; i < atoms.size(); i++) {
                IngredientAtom a = atoms.get(i);
                if (a.isTag) {
                    return null;
                }
                arr.add(new JsonStr(a.id));
            }
            return arr;
        }
        if (atoms.size() == 1) {
            return encodeLegacyAtom(atoms.get(0));
        }
        JsonArr arr = new JsonArr();
        for (int i = 0; i < atoms.size(); i++) {
            arr.add(encodeLegacyAtom(atoms.get(i)));
        }
        return arr;
    }

    private static JsonObj encodeLegacyAtom(IngredientAtom atom) {
        JsonObj obj = new JsonObj();
        obj.put(atom.isTag ? "tag" : "item", new JsonStr(atom.id));
        return obj;
    }

    private static boolean isAllowedItemId(String normalizedId) {
        return normalizedId != null && !ITEM_AIR.equals(normalizedId) && !isBlockedResourceId(normalizedId);
    }

    private static boolean isAllowedTagId(String normalizedId) {
        return normalizedId != null && !isBlockedResourceId(normalizedId);
    }

    private static boolean isBlockedResourceId(String normalizedId) {
        int colon = normalizedId.indexOf(':');
        if (colon <= 0) {
            return true;
        }
        return BLOCKED_NAMESPACES.contains(normalizedId.substring(0, colon));
    }

    private static String normalizeResourceId(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_RESOURCE_ID_CHARS) {
            return null;
        }
        int colon = raw.indexOf(':');
        String ns;
        String path;
        if (colon < 0) {
            ns = NS_MINECRAFT;
            path = raw;
        } else {
            if (colon == 0 || colon + 1 >= raw.length() || raw.indexOf(':', colon + 1) >= 0) {
                return null;
            }
            ns = raw.substring(0, colon);
            path = raw.substring(colon + 1);
        }
        if (!isValidNamespace(ns) || !isValidResourcePath(path)) {
            return null;
        }
        return ns + ":" + path;
    }

    private static boolean isValidNamespace(String ns) {
        if (ns == null || ns.isEmpty()) {
            return false;
        }
        for (int i = 0; i < ns.length(); i++) {
            char c = ns.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidResourcePath(String path) {
        if (path == null || path.isEmpty() || path.indexOf("..") >= 0 || path.indexOf("//") >= 0) {
            return false;
        }
        if (path.charAt(0) == '/' || path.charAt(path.length() - 1) == '/') {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNonMinecraftNamespaced(String normalizedId) {
        int colon = normalizedId.indexOf(':');
        return colon > 0 && !(colon == NS_MINECRAFT.length() && normalizedId.startsWith(NS_MINECRAFT));
    }

    private static boolean isLoaderPrefixedKey(String key) {
        return key != null
            && (key.startsWith("neoforge:")
                || key.startsWith("forge:")
                || key.startsWith("fabric:")
                || key.startsWith("quilt:"));
    }

    private static boolean containsLoaderPrefixedKey(JsonVal val, String parentKey, int depth) {
        if (val == null || depth > MAX_JSON_DEPTH) {
            return true;
        }
        if (val instanceof JsonObj) {
            JsonObj obj = (JsonObj) val;
            for (Map.Entry<String, JsonVal> e : obj.fields.entrySet()) {
                String k = e.getKey();
                if (isLoaderPrefixedKey(k)) {
                    return true;
                }
                if (containsLoaderPrefixedKey(e.getValue(), k, depth + 1)) {
                    return true;
                }
            }
        } else if (val instanceof JsonArr) {
            JsonArr arr = (JsonArr) val;
            for (int i = 0; i < arr.items.size(); i++) {
                if (containsLoaderPrefixedKey(arr.items.get(i), null, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int parseStrictInt(JsonVal val, int min, int max) {
        if (!(val instanceof JsonNum)) {
            return -1;
        }
        String raw = ((JsonNum) val).raw;
        if (raw.isEmpty() || raw.length() > 9) {
            return -1;
        }
        int acc = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            acc = acc * 10 + (c - '0');
            if (acc > max) {
                return -1;
            }
        }
        return acc >= min ? acc : -1;
    }

    static String decodeStrictUtf8(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        int offset = 0;
        if (bytes.length >= 3
            && (bytes[0] & 0xFF) == 0xEF
            && (bytes[1] & 0xFF) == 0xBB
            && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    static JsonVal parseStrictJson(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        return new StrictJsonParser(text, MAX_JSON_DEPTH).parse();
    }

    static byte[] serializeJson(JsonVal val) {
        StringBuilder sb = new StringBuilder(256);
        writeJson(sb, val);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void writeJson(StringBuilder sb, JsonVal val) {
        if (val instanceof JsonObj) {
            JsonObj obj = (JsonObj) val;
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonVal> e : obj.fields.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append('"');
                appendJsonEscaped(sb, e.getKey());
                sb.append("\":");
                writeJson(sb, e.getValue());
            }
            sb.append('}');
        } else if (val instanceof JsonArr) {
            JsonArr arr = (JsonArr) val;
            sb.append('[');
            for (int i = 0; i < arr.items.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                writeJson(sb, arr.items.get(i));
            }
            sb.append(']');
        } else if (val instanceof JsonStr) {
            sb.append('"');
            appendJsonEscaped(sb, ((JsonStr) val).value);
            sb.append('"');
        } else if (val instanceof JsonNum) {
            sb.append(((JsonNum) val).raw);
        } else if (val instanceof JsonBool) {
            sb.append(((JsonBool) val).value ? "true" : "false");
        } else {
            sb.append("null");
        }
    }

    private static void appendJsonEscaped(StringBuilder sb, String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append("\\u00");
                        sb.append(hexDigit((c >> 4) & 0xF));
                        sb.append(hexDigit(c & 0xF));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
    }

    private static char hexDigit(int nibble) {
        return (char) (nibble < 10 ? ('0' + nibble) : ('a' + (nibble - 10)));
    }

    private static final class IngredientAtom {
        final String id;
        final boolean isTag;

        private IngredientAtom(String id, boolean isTag) {
            this.id = id;
            this.isTag = isTag;
        }

        static IngredientAtom item(String id) {
            return new IngredientAtom(id, false);
        }

        static IngredientAtom tag(String id) {
            return new IngredientAtom(id, true);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof IngredientAtom)) {
                return false;
            }
            IngredientAtom other = (IngredientAtom) obj;
            return this.isTag == other.isTag && this.id.equals(other.id);
        }

        @Override
        public int hashCode() {
            return this.id.hashCode() * 31 + (this.isTag ? 1 : 0);
        }
    }

    abstract static class JsonVal {
    }

    static final class JsonNull extends JsonVal {
        static final JsonNull INSTANCE = new JsonNull();

        private JsonNull() {
        }
    }

    static final class JsonBool extends JsonVal {
        static final JsonBool TRUE = new JsonBool(true);
        static final JsonBool FALSE = new JsonBool(false);
        final boolean value;

        private JsonBool(boolean value) {
            this.value = value;
        }
    }

    static final class JsonNum extends JsonVal {
        final String raw;

        JsonNum(String raw) {
            this.raw = raw;
        }
    }

    static final class JsonStr extends JsonVal {
        final String value;

        JsonStr(String value) {
            this.value = value;
        }
    }

    static final class JsonArr extends JsonVal {
        final List<JsonVal> items = new ArrayList<JsonVal>();

        void add(JsonVal val) {
            items.add(val);
        }
    }

    static final class JsonObj extends JsonVal {
        final LinkedHashMap<String, JsonVal> fields = new LinkedHashMap<String, JsonVal>();

        void put(String key, JsonVal val) {
            fields.put(key, val);
        }

        JsonVal get(String key) {
            return fields.get(key);
        }

        String getString(String key) {
            JsonVal v = fields.get(key);
            return v instanceof JsonStr ? ((JsonStr) v).value : null;
        }
    }

    /** Strict RFC 8259 recursive-descent JSON parser rejecting duplicate keys and lone surrogates. */
    private static final class StrictJsonParser {
        private final String s;
        private final int len;
        private final int maxDepth;
        private int pos;
        private boolean invalid;

        StrictJsonParser(String s, int maxDepth) {
            this.s = s;
            this.len = s.length();
            this.maxDepth = maxDepth;
        }

        JsonVal parse() {
            skipWs();
            if (pos >= len) {
                return null;
            }
            JsonVal v = parseValue(0);
            if (invalid) {
                return null;
            }
            skipWs();
            return pos == len ? v : null;
        }

        private JsonVal parseValue(int depth) {
            if (depth > maxDepth || pos >= len) {
                invalid = true;
                return null;
            }
            char c = s.charAt(pos);
            if (c == '{') {
                return parseObject(depth);
            }
            if (c == '[') {
                return parseArray(depth);
            }
            if (c == '"') {
                String str = readString();
                if (str == null) {
                    invalid = true;
                    return null;
                }
                return new JsonStr(str);
            }
            if (c == 't' && s.startsWith("true", pos)) {
                pos += 4;
                return JsonBool.TRUE;
            }
            if (c == 'f' && s.startsWith("false", pos)) {
                pos += 5;
                return JsonBool.FALSE;
            }
            if (c == 'n' && s.startsWith("null", pos)) {
                pos += 4;
                return JsonNull.INSTANCE;
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return readNumber();
            }
            invalid = true;
            return null;
        }

        private JsonObj parseObject(int depth) {
            pos++;
            skipWs();
            JsonObj obj = new JsonObj();
            if (pos < len && s.charAt(pos) == '}') {
                pos++;
                return obj;
            }
            while (pos < len) {
                if (s.charAt(pos) != '"') {
                    invalid = true;
                    return null;
                }
                String key = readString();
                if (key == null || obj.fields.containsKey(key)) {
                    invalid = true;
                    return null;
                }
                skipWs();
                if (pos >= len || s.charAt(pos) != ':') {
                    invalid = true;
                    return null;
                }
                pos++;
                skipWs();
                JsonVal val = parseValue(depth + 1);
                if (invalid) {
                    return null;
                }
                obj.put(key, val);
                skipWs();
                if (pos >= len) {
                    invalid = true;
                    return null;
                }
                char c = s.charAt(pos);
                if (c == ',') {
                    pos++;
                    skipWs();
                } else if (c == '}') {
                    pos++;
                    return obj;
                } else {
                    invalid = true;
                    return null;
                }
            }
            invalid = true;
            return null;
        }

        private JsonArr parseArray(int depth) {
            pos++;
            skipWs();
            JsonArr arr = new JsonArr();
            if (pos < len && s.charAt(pos) == ']') {
                pos++;
                return arr;
            }
            while (pos < len) {
                JsonVal val = parseValue(depth + 1);
                if (invalid) {
                    return null;
                }
                arr.add(val);
                skipWs();
                if (pos >= len) {
                    invalid = true;
                    return null;
                }
                char c = s.charAt(pos);
                if (c == ',') {
                    pos++;
                    skipWs();
                } else if (c == ']') {
                    pos++;
                    return arr;
                } else {
                    invalid = true;
                    return null;
                }
            }
            invalid = true;
            return null;
        }

        private String readString() {
            pos++;
            int start = pos;
            StringBuilder sb = null;
            boolean pendingHighSurrogate = false;
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    if (pendingHighSurrogate) {
                        return null;
                    }
                    return sb != null ? sb.toString() : s.substring(start, pos - 1);
                }
                char decoded;
                if (c == '\\') {
                    if (pos >= len) {
                        return null;
                    }
                    if (sb == null) {
                        sb = new StringBuilder(pos - start + 16);
                        sb.append(s, start, pos - 1);
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': decoded = '"'; break;
                        case '\\': decoded = '\\'; break;
                        case '/': decoded = '/'; break;
                        case 'b': decoded = '\b'; break;
                        case 'f': decoded = '\f'; break;
                        case 'n': decoded = '\n'; break;
                        case 'r': decoded = '\r'; break;
                        case 't': decoded = '\t'; break;
                        case 'u':
                            if (pos + 4 > len) {
                                return null;
                            }
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                int d = Character.digit(s.charAt(pos++), 16);
                                if (d < 0) {
                                    return null;
                                }
                                code = (code << 4) | d;
                            }
                            decoded = (char) code;
                            break;
                        default:
                            return null;
                    }
                    if (!trackSurrogate(decoded, pendingHighSurrogate)) {
                        return null;
                    }
                    pendingHighSurrogate = Character.isHighSurrogate(decoded);
                    sb.append(decoded);
                } else if (c < 0x20) {
                    return null;
                } else {
                    if (!trackSurrogate(c, pendingHighSurrogate)) {
                        return null;
                    }
                    pendingHighSurrogate = Character.isHighSurrogate(c);
                    if (sb != null) {
                        sb.append(c);
                    }
                }
            }
            return null;
        }

        private static boolean trackSurrogate(char c, boolean pendingHigh) {
            if (pendingHigh) {
                return Character.isLowSurrogate(c);
            }
            return !Character.isLowSurrogate(c);
        }

        private JsonNum readNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
                if (pos >= len) {
                    invalid = true;
                    return null;
                }
            }
            char c = s.charAt(pos);
            if (c == '0') {
                pos++;
            } else if (c >= '1' && c <= '9') {
                pos++;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            } else {
                invalid = true;
                return null;
            }
            if (pos < len && s.charAt(pos) == '.') {
                pos++;
                if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    invalid = true;
                    return null;
                }
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    invalid = true;
                    return null;
                }
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            return new JsonNum(s.substring(start, pos));
        }

        private void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    return;
                }
            }
        }
    }
}