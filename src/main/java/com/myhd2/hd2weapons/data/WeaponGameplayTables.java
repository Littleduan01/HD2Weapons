package com.myhd2.hd2weapons.data;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Single-source gameplay tables loaded from packaged {@code data/hd2weapons/gameplay_tables.json} (D11=A).
 *
 * <p>Pure Gson + JDK (no Minecraft classes) so both {@code AmmoModeState}, {@code HD2WeaponRegistry}
 * and {@code HD2Mission}'s launch loadout can share the exact same table with a safe fallback.
 */
public final class WeaponGameplayTables {

    private static final String RESOURCE = "/data/hd2weapons/gameplay_tables.json";
    private static final Gson GSON = new Gson();

    private static final List<String> DEFAULT_AMMO_MODE_GUNS = List.of("zeta:ac7");
    private static final List<String> DEFAULT_CORE_STRATAGEMS =
            List.of("hd2weapons:reinforce", "hd2weapons:resupply", "hd2weapons:data_upload");

    private static volatile JsonObject cached;

    private WeaponGameplayTables() {
    }

    private static JsonObject root() {
        JsonObject local = cached;
        if (local != null) {
            return local;
        }
        JsonObject loaded = new JsonObject();
        try (InputStream in = WeaponGameplayTables.class.getResourceAsStream(RESOURCE)) {
            if (in != null) {
                JsonObject parsed = GSON.fromJson(
                        new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
                if (parsed != null) {
                    loaded = parsed;
                }
            }
        } catch (Exception ignored) {
            // Keep fallback tables below; callers never crash on a missing/broken table resource.
        }
        cached = loaded;
        return loaded;
    }

    public static List<String> ammoModeGunIds() {
        return stringList(root().getAsJsonArray("ammoModeGuns"), DEFAULT_AMMO_MODE_GUNS);
    }

    public static List<String> coreDefaultStratagems() {
        return stringList(root().getAsJsonArray("coreDefaultStratagems"), DEFAULT_CORE_STRATAGEMS);
    }

    private static List<String> stringList(JsonArray arr, List<String> fallback) {
        if (arr == null || arr.isEmpty()) {
            return fallback;
        }
        List<String> copy = new java.util.ArrayList<>();
        for (var el : arr) {
            try {
                if (el != null && el.isJsonPrimitive()) {
                    copy.add(el.getAsString());
                }
            } catch (Exception ignored) {
                // skip malformed element
            }
        }
        return copy.isEmpty() ? fallback : List.copyOf(copy);
    }

    /** Package-private hook for offline unit tests to inject a parsed JsonObject. */
    static void setRootForTest(JsonObject root) {
        cached = root;
    }
}
