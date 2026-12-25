package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostDiagRing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Read-only, bounded {@code <gameDir>/config/<mod_id>.bcfg} lookup used to gate declarative
 * {@code data/<ns>/marrow_worldgen/*.json} entries before {@code MinecraftServer.createLevels()}.
 *
 * <p>Matches {@code packages/core/bcfg/lib.blood} and {@code packages/runtime/state.blood}:
 * {@code Save.cfg_set("<mod_id>.<subkey>", value)} persists {@code <subkey> = <value>} inside
 * {@code <gameDir>/config/<mod_id>.bcfg}. Supports UTF-8 BOM, LF/CRLF, {@code #}/{@code //}/{@code ;}
 * comments, {@code [section]} headers flattened to {@code section.key}, {@code =} and {@code :}
 * separators, and double-quoted strings with {@code \"}, {@code \\}, {@code \n}, {@code \r},
 * {@code \t} escapes.
 */
public final class Mc264WorldgenConfig {
    /** Maximum bytes read from any single {@code <mod_id>.bcfg} file (1 MiB). */
    public static final long MAX_FILE_BYTES = 1_048_576L;
    /** Maximum cached entries loaded from one {@code .bcfg} file. */
    public static final int MAX_ENTRIES_PER_FILE = 8192;
    /** Empty config view that always returns caller defaults. */
    public static final Mc264WorldgenConfig EMPTY = new Mc264WorldgenConfig(null, Map.of(), null);

    private final Path configDir;
    private final Map<String, String> overrides;
    private final HashMap<String, Map<String, String>> loadedFiles = new HashMap<>();
    private final HostDiagRing diag;

    private Mc264WorldgenConfig(Path configDir, Map<String, String> overrides, HostDiagRing diag) {
        this.configDir = configDir;
        this.overrides = overrides;
        this.diag = diag;
    }

    /** Creates a lazy {@code .bcfg} reader rooted at {@code <gameDir>/config}. */
    public static Mc264WorldgenConfig fromGameDir(Path gameDir, HostDiagRing diag) {
        if (gameDir == null) {
            return EMPTY;
        }
        Path cfg = gameDir.toAbsolutePath().normalize().resolve("config");
        return new Mc264WorldgenConfig(cfg, Map.of(), diag);
    }

    /** Creates an in-memory config view keyed by {@code "<mod_id>.<subkey>"} (for tests). */
    public static Mc264WorldgenConfig fromMap(Map<String, String> entries) {
        if (entries == null || entries.isEmpty()) {
            return EMPTY;
        }
        return new Mc264WorldgenConfig(null, Collections.unmodifiableMap(new HashMap<>(entries)), null);
    }

    /**
     * Evaluates optional {@code config_key}, {@code config_default} (default {@code true}), and
     * {@code invert} (default {@code false}) fields on a declarative worldgen JSON object.
     */
    public boolean isEnabled(JsonObject obj, String defaultModId) {
        if (obj == null) {
            return true;
        }
        boolean invert = optBooleanField(obj, "invert", false);
        String key = optStringField(obj, "config_key");
        if (key == null || key.isEmpty()) {
            return !invert;
        }
        boolean def = optBooleanField(obj, "config_default", true);
        boolean val = getBoolean(key, defaultModId, def);
        return invert ? !val : val;
    }

    /** Returns the raw string value for {@code key} ({@code <mod_id>.<subkey>} or {@code <subkey>}), or {@code null}. */
    public String getRaw(String key, String defaultModId) {
        if (key == null || key.isEmpty() || key.length() > 512) {
            return null;
        }
        String modId;
        String subkey;
        int dot = key.indexOf('.');
        if (dot > 0 && dot + 1 < key.length()) {
            modId = key.substring(0, dot);
            subkey = key.substring(dot + 1);
        } else if (dot < 0 && defaultModId != null && !defaultModId.isEmpty()) {
            modId = defaultModId;
            subkey = key;
        } else {
            return null;
        }
        if (!isValidModId(modId)) {
            return null;
        }
        String scoped = modId + "." + subkey;
        if (!overrides.isEmpty()) {
            String ov = overrides.get(scoped);
            if (ov != null) {
                return ov;
            }
        }
        if (configDir == null) {
            return null;
        }
        Map<String, String> fileMap = loadModFile(modId);
        return fileMap.get(subkey);
    }

    /** Parses a boolean config value ({@code true/1/yes/on} or {@code false/0/no/off}). */
    public boolean getBoolean(String key, String defaultModId, boolean defaultValue) {
        String raw = getRaw(key, defaultModId);
        if (raw == null) {
            return defaultValue;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "true", "1", "yes", "on" -> true;
            case "false", "0", "no", "off" -> false;
            default -> defaultValue;
        };
    }

    /** Parses a signed integer config value clamped to {@code [min, max]}, or {@code defaultValue}. */
    public int getIntClamped(String key, String defaultModId, int defaultValue, int min, int max) {
        String raw = getRaw(key, defaultModId);
        if (raw == null) {
            return defaultValue;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(s);
            if (parsed < min) {
                return min;
            }
            if (parsed > max) {
                return max;
            }
            return (int) parsed;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /** Parses a finite double config value, or {@code defaultValue} if missing or invalid. */
    public double getDouble(String key, String defaultModId, double defaultValue) {
        String raw = getRaw(key, defaultModId);
        if (raw == null) {
            return defaultValue;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return defaultValue;
        }
        try {
            double parsed = Double.parseDouble(s);
            return Double.isFinite(parsed) ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /** Validates a {@code .bcfg} mod identifier ({@code [a-z0-9_-]{1,64}}, excluding {@code marrow}). */
    public static boolean isValidModId(String modId) {
        if (modId == null || modId.isEmpty() || modId.length() > 64 || "marrow".equals(modId)) {
            return false;
        }
        for (int i = 0; i < modId.length(); i++) {
            char c = modId.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private synchronized Map<String, String> loadModFile(String modId) {
        Map<String, String> cached = loadedFiles.get(modId);
        if (cached != null) {
            return cached;
        }
        Map<String, String> parsed = Map.of();
        Path file = configDir.resolve(modId + ".bcfg").normalize();
        if (file.getParent() != null && file.getParent().equals(configDir)
            && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                long size = Files.size(file);
                if (size >= 0L && size <= MAX_FILE_BYTES) {
                    byte[] bytes = Files.readAllBytes(file);
                    if (bytes.length <= MAX_FILE_BYTES) {
                        parsed = parseBcfg(new String(bytes, StandardCharsets.UTF_8));
                    }
                } else if (diag != null) {
                    diag.warn("WG_CFG_TOO_LARGE", "Skipping oversized config/" + modId + ".bcfg (" + size + " B)");
                }
            } catch (IOException e) {
                if (diag != null) {
                    diag.warn("WG_CFG_READ_FAIL", "Failed reading config/" + modId + ".bcfg: " + e.getMessage());
                }
            }
        }
        loadedFiles.put(modId, parsed);
        return parsed;
    }

    /** Parses a {@code .bcfg} UTF-8 document into a flattened {@code key -> value} map. */
    static Map<String, String> parseBcfg(String src) {
        if (src == null || src.isEmpty()) {
            return Map.of();
        }
        int start = src.charAt(0) == '\uFEFF' ? 1 : 0;
        HashMap<String, String> out = new HashMap<>();
        String section = "";
        int len = src.length();
        int pos = start;
        while (pos < len) {
            int nl = src.indexOf('\n', pos);
            int end = nl >= 0 ? nl : len;
            String line = src.substring(pos, end).trim();
            pos = nl >= 0 ? nl + 1 : len;
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) {
                continue;
            }
            if (line.charAt(0) == '[' && line.charAt(line.length() - 1) == ']') {
                section = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int eq = line.indexOf('=');
            int colon = line.indexOf(':');
            int sep;
            if (eq >= 0 && colon >= 0) {
                sep = Math.min(eq, colon);
            } else {
                sep = Math.max(eq, colon);
            }
            if (sep <= 0) {
                continue;
            }
            String k = line.substring(0, sep).trim();
            if (k.isEmpty()) {
                continue;
            }
            String fullKey = section.isEmpty() ? k : section + "." + k;
            String rawVal = line.substring(sep + 1).trim();
            String val = decodeValue(rawVal);
            if (out.containsKey(fullKey) || out.size() < MAX_ENTRIES_PER_FILE) {
                out.put(fullKey, val);
            }
        }
        return out.isEmpty() ? Map.of() : Collections.unmodifiableMap(out);
    }

    private static String decodeValue(String raw) {
        if (raw.length() >= 2 && raw.charAt(0) == '"') {
            StringBuilder sb = new StringBuilder(raw.length());
            boolean escaped = false;
            for (int i = 1; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (escaped) {
                    switch (c) {
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        default -> sb.append(c);
                    }
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    return sb.toString();
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return raw;
    }

    static String optStringField(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        return p.isString() ? p.getAsString() : null;
    }

    static boolean optBooleanField(JsonObject obj, String key, boolean def) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return def;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        return p.isBoolean() ? p.getAsBoolean() : def;
    }
}