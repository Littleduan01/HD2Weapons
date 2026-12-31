package com.myhd2.hd2weapons.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Pure-Gson incremental override helpers for {@code config/hd2weapons/weapons/} (D11=A).
 *
 * <p>Zero Minecraft / NeoForge classes are referenced here so the delta/merge logic can be
 * unit-tested offline with plain {@code javac} + {@code java} (plus Gson).
 *
 * <ul>
 *   <li>Read side: {@link #merge} overlays only fields explicitly present in the config file
 *       on top of the packaged jar default JSON; missing fields inherit packaged defaults.</li>
 *   <li>Write side: {@link #writeOverlay} writes only fields whose values differ from packaged
 *       defaults, and deletes the overlay file when nothing differs.</li>
 * </ul>
 */
public final class WeaponConfigDelta {

    private static final Gson GSON_PRETTY = new GsonBuilder().setPrettyPrinting().create();

    private WeaponConfigDelta() {
    }

    /** Converts a gun id like {@code zeta:ac7} to the historical overlay file name {@code zeta_ac7.json}. */
    public static String fileNameFor(String gunId) {
        if (gunId == null || gunId.isBlank()) {
            throw new IllegalArgumentException("blank gunId");
        }
        String id = gunId.trim();
        int colon = id.indexOf(':');
        if (colon < 0) {
            return "minecraft_" + id + ".json";
        }
        String ns = id.substring(0, colon);
        String path = id.substring(colon + 1);
        if (!ns.matches("[a-z0-9_.-]+") || ns.contains("..")
                || !path.matches("[a-z0-9_.-]+") || path.contains("..")) {
            throw new IllegalArgumentException("invalid gunId for overlay file: " + gunId);
        }
        return ns + "_" + path + ".json";
    }

    /**
     * Returns a new JsonObject with {@code overlay} merged onto a deep copy of {@code base}.
     * Both objects' {@code JsonObject} children are merged recursively; every other explicit
     * value (including 0, false and empty string) in {@code overlay} wins. {@code JsonNull}
     * values in {@code overlay} are ignored so a handwritten null cannot wipe out a valid number.
     */
    public static JsonObject merge(JsonObject base, JsonObject overlay) {
        JsonObject result = base != null ? base.deepCopy() : new JsonObject();
        if (overlay == null) {
            return result;
        }
        for (var entry : overlay.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            if (value == null || value instanceof JsonNull) {
                continue;
            }
            JsonElement existing = result.get(key);
            if (existing != null && existing.isJsonObject() && value.isJsonObject()) {
                result.add(key, merge(existing.getAsJsonObject(), value.getAsJsonObject()));
            } else {
                result.add(key, value.deepCopy());
            }
        }
        return result;
    }

    /**
     * Computes the minimal delta from {@code base} to {@code full}: only keys in {@code full}
     * whose value differs from {@code base} (or is absent in {@code base}) are emitted.
     * Documentation keys starting with {@code _} and {@code gunId} are skipped in the returned delta
     * (callers add {@code gunId} explicitly so identity is always clear).
     */
    public static JsonObject diff(JsonObject base, JsonObject full) {
        JsonObject out = new JsonObject();
        if (full == null) {
            return out;
        }
        for (var entry : full.entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("_") || "gunId".equals(key)) {
                continue;
            }
            JsonElement fullVal = entry.getValue();
            if (fullVal == null || fullVal instanceof JsonNull) {
                continue;
            }
            JsonElement baseVal = base != null ? base.get(key) : null;
            if (fullVal.isJsonObject() && baseVal != null && baseVal.isJsonObject()) {
                JsonObject sub = diff(baseVal.getAsJsonObject(), fullVal.getAsJsonObject());
                if (sub.size() > 0) {
                    out.add(key, sub);
                }
            } else if (!jsonValueEquals(baseVal, fullVal)) {
                out.add(key, fullVal.deepCopy());
            }
        }
        return out;
    }

    static boolean jsonValueEquals(JsonElement a, JsonElement b) {
        if (a == null || a instanceof JsonNull) {
            return b == null || b instanceof JsonNull;
        }
        if (b == null || b instanceof JsonNull) {
            return false;
        }
        if (a instanceof JsonPrimitive pa && b instanceof JsonPrimitive pb) {
            if (pa.isNumber() && pb.isNumber()) {
                try {
                    return new BigDecimal(pa.getAsString())
                            .compareTo(new BigDecimal(pb.getAsString())) == 0;
                } catch (NumberFormatException ignored) {
                    return Double.compare(pa.getAsDouble(), pb.getAsDouble()) == 0;
                }
            }
            if (pa.isBoolean() || pb.isBoolean()) {
                return pa.isBoolean() && pb.isBoolean()
                        && pa.getAsBoolean() == pb.getAsBoolean();
            }
            return pa.getAsString().equals(pb.getAsString());
        }
        return a.equals(b);
    }

    /**
     * Writes the incremental overlay for one gun (or deletes the overlay file if nothing differs).
     * Only ever touches this single {@code <ns>_<path>.json} file; never recursively deletes anything.
     *
     * @return {@code true} on success (written delta file, or removed redundant overlay file)
     */
    public static boolean writeOverlay(Path configDir, JsonObject base, JsonObject fullDef, String gunId) {
        Path rootNorm = configDir.toAbsolutePath().normalize();
        Path target = rootNorm.resolve(fileNameFor(gunId)).normalize();
        if (!target.startsWith(rootNorm)) {
            return false;
        }
        try {
            JsonObject delta = base != null ? diff(base, fullDef) : withoutDocAndId(fullDef);
            if (delta.size() == 0) {
                Files.deleteIfExists(target);
                return true;
            }
            Files.createDirectories(configDir);
            JsonObject fileJson = new JsonObject();
            fileJson.addProperty("_comment",
                    "Incremental HD2 override ( D11): only fields differing from packaged jar defaults. "
                            + "Missing fields inherit packaged defaults; delete this file to restore defaults.");
            fileJson.addProperty("gunId", gunId);
            for (var entry : delta.entrySet()) {
                fileJson.add(entry.getKey(), entry.getValue().deepCopy());
            }
            try (Writer writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
                GSON_PRETTY.toJson(fileJson, writer);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static JsonObject withoutDocAndId(JsonObject fullDef) {
        JsonObject copy = fullDef != null ? fullDef.deepCopy() : new JsonObject();
        java.util.List<String> toRemove = new java.util.ArrayList<>();
        for (var entry : copy.entrySet()) {
            String k = entry.getKey();
            if (k.startsWith("_") || "gunId".equals(k)) {
                toRemove.add(k);
            }
        }
        for (String k : toRemove) {
            copy.remove(k);
        }
        return copy;
    }
}
