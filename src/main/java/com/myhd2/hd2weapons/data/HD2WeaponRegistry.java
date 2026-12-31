package com.myhd2.hd2weapons.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.AddReloadListenerEvent;

import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Loads HD2 weapon metadata and caches the result.
 * <p>
 * Two sources, in priority order:
 * <ol>
 *   <li>{@code data/hd2weapons/weapons/*.json} shipped inside the mod jar - the
 *       HD2 1:1 defaults.</li>
 *   <li>{@code config/hd2weapons/weapons/*.json} on the server machine - written by
 *       {@code /hd2weapon set} and by the local web editor. Any gun present here wins
 *       over the packaged copy, so a server operator can retune without rebuilding.</li>
 * </ol>
 * Read once on startup / resource reload / explicit {@code /hd2weapon reload} - never on
 * the hit path (task rule 53).
 */
public final class HD2WeaponRegistry {

    private static final String DIRECTORY = "weapons";
    private static final Gson GSON = new Gson();
    private static final Gson GSON_PRETTY = new GsonBuilder().setPrettyPrinting().create();

    /** Writable overlay directory: {@code <server>/config/hd2weapons/weapons}. */
    public static final Path CONFIG_DIR =
            FMLPaths.CONFIGDIR.get().resolve("hd2weapons").resolve(DIRECTORY);

    private static final Map<ResourceLocation, HD2WeaponDefinition> BY_GUN = new HashMap<>();

    /** Raw packaged jar default JSON per gun, used as the merge base and diff baseline (D11=A). */
    private static final Map<ResourceLocation, JsonObject> PACKAGED_JSON = new HashMap<>();

    /** Last loaded packaged defaults, kept so reloadOverlay() can drop deleted overrides immediately. */
    private static volatile Map<ResourceLocation, HD2WeaponDefinition> PACKAGED_DEFS = Map.of();

    private HD2WeaponRegistry() {
    }

    public static void onAddReloadListener(AddReloadListenerEvent event) {
        // Read on startup / resource reload only - never on the hit path.
        event.addListener((ResourceManagerReloadListener) HD2WeaponRegistry::apply);
    }

    // ------------------------------------------------------------------ loading

    private static Map<ResourceLocation, HD2WeaponDefinition> loadPackaged(ResourceManager manager) {
        Map<ResourceLocation, HD2WeaponDefinition> loaded = new HashMap<>();
        Map<ResourceLocation, Resource> found = manager.listResources(DIRECTORY,
                id -> id.getPath().endsWith(".json"));

        found.forEach((fileId, resource) -> {
            try (Reader reader = new InputStreamReader(resource.open(), StandardCharsets.UTF_8)) {
                JsonObject raw = GSON.fromJson(reader, JsonObject.class);
                HD2WeaponDefinition def = parse(raw);
                if (def != null) {
                    loaded.put(def.gunId(), def);
                    PACKAGED_JSON.put(def.gunId(), raw.deepCopy());
                }
            } catch (Exception e) {
                HD2Weapons.logger().error("[HD2Weapons] failed to read HD2 metadata {}", fileId, e);
            }
        });
        return loaded;
    }

    /**
     * Reads the writable {@code config/hd2weapons/weapons} overlay.
     * <p>
     * Missing directory is normal - it simply means nobody has retuned anything yet.
     * Each overlay file is merged on top of the packaged default JSON (D11=A), so only the
     * fields explicitly present in the overlay override packaged values; omitted fields inherit
     * the latest packaged jar defaults instead of legacy hardcoded 0/1 fallbacks.
     */
    public static Map<ResourceLocation, HD2WeaponDefinition> loadOverlay() {
        Map<ResourceLocation, HD2WeaponDefinition> loaded = new HashMap<>();
        if (!Files.isDirectory(CONFIG_DIR)) {
            return loaded;
        }
        try (Stream<Path> files = Files.list(CONFIG_DIR)) {
            files.filter(p -> p.getFileName().toString().endsWith(".json")).forEach(path -> {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    JsonObject overlayJson = GSON.fromJson(reader, JsonObject.class);
                    if (overlayJson == null) {
                        return;
                    }
                    ResourceLocation gunId = null;
                    if (overlayJson.has("gunId")) {
                        gunId = ResourceLocation.tryParse(overlayJson.get("gunId").getAsString());
                    }
                    if (gunId == null) {
                        // Legacy files missing gunId: match by conventional <ns>_<path>.json name.
                        String fileName = path.getFileName().toString();
                        for (var entry : PACKAGED_JSON.entrySet()) {
                            if (WeaponConfigDelta.fileNameFor(entry.getKey().toString()).equals(fileName)) {
                                gunId = entry.getKey();
                                overlayJson.addProperty("gunId", gunId.toString());
                                break;
                            }
                        }
                    }
                    if (gunId == null) {
                        return;
                    }
                    JsonObject base = PACKAGED_JSON.get(gunId);
                    JsonObject effective = base != null
                            ? WeaponConfigDelta.merge(base, overlayJson) : overlayJson;
                    HD2WeaponDefinition def = parse(effective);
                    if (def != null) {
                        loaded.put(def.gunId(), def);
                    }
                } catch (Exception e) {
                    HD2Weapons.logger().error("[HD2Weapons] failed to read override {}", path, e);
                }
            });
        } catch (Exception e) {
            HD2Weapons.logger().error("[HD2Weapons] failed to list {}", CONFIG_DIR, e);
        }
        return loaded;
    }

    /** Builds a definition from one JSON object; null when the file is not a weapon. */
    private static HD2WeaponDefinition parse(JsonObject json) {
        if (json == null || !json.has("gunId")) {
            return null;
        }
        ResourceLocation gunId = ResourceLocation.parse(json.get("gunId").getAsString());
        return new HD2WeaponDefinition(
                gunId,
                json.has("displayName") ? json.get("displayName").getAsString() : gunId.getPath(),
                // HD2 "Standard Damage". 0 means "keep whatever TaCZ says".
                json.has("standardDamage") ? json.get("standardDamage").getAsFloat() : 0.0f,
                json.has("penetration") ? json.get("penetration").getAsInt() : 0,
                // HD2 "Durable Damage". Defaults to 0 so a weapon without it is
                // weak against armoured parts rather than accidentally strong.
                json.has("durableDamage") ? json.get("durableDamage").getAsFloat() : 0.0f,
                json.has("armorDamageMultiplier")
                        ? json.get("armorDamageMultiplier").getAsFloat() : 1.0f,
                json.has("limbDamageMultiplier")
                        ? json.get("limbDamageMultiplier").getAsFloat() : 1.0f,
                json.has("stagger") ? json.get("stagger").getAsFloat() : 1.0f,
                // HD2 impact explosion (AC-8: 150, CB-9: 350). 0 = pure kinetic round.
                json.has("impactExplosionDamage")
                        ? json.get("impactExplosionDamage").getAsFloat() : 0.0f,
                json.has("impactExplosionRadius")
                        ? json.get("impactExplosionRadius").getAsFloat() : 0.0f,
                // HD2 "innerRadius" - the full-damage radius. 0 = not specified, and
                // HD2WeaponDefinition.effectiveInnerRadius() falls back to half the outer
                // radius. Do NOT hardcode half here: the real HD2 ratio is per weapon and
                // runs 0.167..0.767 (see that method).
                json.has("impactExplosionInnerRadius")
                        ? json.get("impactExplosionInnerRadius").getAsFloat() : 0.0f,
                // 0 = not specified. NOT defaulted to the direct-hit penetration - see
                // HD2WeaponDefinition.explosionPenetration() and 0005H section 42.
                json.has("impactExplosionPenetration")
                        ? json.get("impactExplosionPenetration").getAsInt() : 0,
                // HD2 "Demolition Force" (ADR-008): can this weapon's blast open a bug hole.
                // 0 = not declared, and the arming call site then uses
                // BlastEntity.DEFAULT_DEMOLITION_FORCE (30 = a grenade). Deliberately NOT
                // derived from `penetration` or from the explosion damage: the wiki states
                // both are irrelevant to the demolition check, so deriving it would be wrong
                // on exactly the weapons where it matters.
                json.has("demolitionForce")
                        ? json.get("demolitionForce").getAsInt() : 0,
                // Let the GunPack's Lua script scale the HD2 damage (Railgun charge x2.5).
                json.has("gunpackBlastGate") && json.get("gunpackBlastGate").getAsBoolean(),
                json.has("gunpackScaling") && json.get("gunpackScaling").getAsBoolean(),
                json.has("hd2Source") ? json.get("hd2Source").getAsString() : "",
                json.has("weaponSlot")
                        ? HD2WeaponDefinition.WeaponSlot.valueOf(json.get("weaponSlot").getAsString())
                        : HD2WeaponDefinition.WeaponSlot.UNSPECIFIED);
    }

    private static void apply(ResourceManager manager) {
        PACKAGED_JSON.clear();
        Map<ResourceLocation, HD2WeaponDefinition> loaded = loadPackaged(manager);
        int packaged = loaded.size();
        PACKAGED_DEFS = Map.copyOf(loaded);
        Map<ResourceLocation, HD2WeaponDefinition> overlay = loadOverlay();
        loaded.putAll(overlay);

        BY_GUN.clear();
        BY_GUN.putAll(loaded);
        HD2Weapons.logger().info(
                "[HD2Weapons] loaded {} HD2 weapon definition(s) ({} packaged, {} overlay)",
                BY_GUN.size(), packaged, overlay.size());
        BY_GUN.values().forEach(def -> HD2Weapons.logger().info(
                "[HD2Weapons]   {} [{}] pen={} std={} durable={} stagger={} exp={} demo={} src={}",
                def.gunId(), def.label(), def.penetration(), def.standardDamage(),
                def.durableDamage(), def.stagger(),
                def.explodesOnImpact()
                        ? String.format("%.0f@%.1fm", def.impactExplosionDamage(),
                                def.impactExplosionRadius())
                        : "-",
                // 0 = not declared; the blast then carries DEFAULT_DEMOLITION_FORCE (30).
                def.demolitionForce(),
                def.hd2Source().isBlank() ? "-" : def.hd2Source()));
    }

    /**
     * Re-reads the writable overlay on top of the cached packaged defaults.
     * <p>
     * Used by {@code /hd2weapon reload} so an edit made in the web editor takes effect
     * without a full server restart. Packaged values cannot change while the jar is loaded;
     * rebuilding from {@link #PACKAGED_DEFS} ensures deleted or reset overlay files immediately
     * fall back to packaged values instead of leaving stale in-memory overrides behind (D11=A).
     */
    public static int reloadOverlay() {
        Map<ResourceLocation, HD2WeaponDefinition> merged = new HashMap<>(PACKAGED_DEFS);
        Map<ResourceLocation, HD2WeaponDefinition> overlay = loadOverlay();
        merged.putAll(overlay);
        BY_GUN.clear();
        BY_GUN.putAll(merged);
        HD2Weapons.logger().info("[HD2Weapons] overlay reload: {} definition(s)", overlay.size());
        return overlay.size();
    }

    // ------------------------------------------------------------------ mutation

    /** Replaces the in-memory definition. Takes effect on the very next hit. */
    public static void override(HD2WeaponDefinition def) {
        if (def != null && def.gunId() != null) {
            BY_GUN.put(def.gunId(), def);
        }
    }

    /**
     * Persists a definition as an incremental overlay (D11=A): only fields differing from the
     * packaged jar default JSON are written; when every field matches packaged defaults, the
     * overlay file is deleted so the gun inherits future packaged updates cleanly.
     *
     * @return true when the file was written or removed
     */
    public static boolean persist(HD2WeaponDefinition def) {
        if (def == null || def.gunId() == null) {
            return false;
        }
        try {
            JsonObject base = PACKAGED_JSON.get(def.gunId());
            JsonObject full = toFullJson(def, base);
            boolean ok = WeaponConfigDelta.writeOverlay(CONFIG_DIR, base, full, def.gunId().toString());
            if (!ok) {
                HD2Weapons.logger().error("[HD2Weapons] failed to persist {}", def.gunId());
            }
            return ok;
        } catch (Exception e) {
            HD2Weapons.logger().error("[HD2Weapons] failed to persist {}", def.gunId(), e);
            return false;
        }
    }

    /** Full 17-field JSON view of a definition; includes explicit 0 values so reverting to 0 is diffable. */
    private static JsonObject toFullJson(HD2WeaponDefinition def, JsonObject base) {
        JsonObject json = new JsonObject();
        json.addProperty("gunId", def.gunId().toString());
        json.addProperty("displayName", def.label());
        json.addProperty("standardDamage", def.standardDamage());
        json.addProperty("penetration", def.penetration());
        json.addProperty("durableDamage", def.durableDamage());
        json.addProperty("armorDamageMultiplier", def.armorDamageMultiplier());
        json.addProperty("limbDamageMultiplier", def.limbDamageMultiplier());
        json.addProperty("stagger", def.stagger());
        json.addProperty("impactExplosionDamage", def.impactExplosionDamage());
        json.addProperty("impactExplosionRadius", def.impactExplosionRadius());
        json.addProperty("impactExplosionInnerRadius", def.impactExplosionInnerRadius());
        json.addProperty("impactExplosionPenetration", def.impactExplosionPenetration());
        json.addProperty("demolitionForce", def.demolitionForce());
        json.addProperty("gunpackBlastGate", def.gunpackBlastGate());
        json.addProperty("gunpackScaling", def.gunpackScaling());
        if (def.weaponSlot() != HD2WeaponDefinition.WeaponSlot.UNSPECIFIED
                || (base != null && base.has("weaponSlot"))) {
            json.addProperty("weaponSlot", def.weaponSlot().name());
        }
        if (!def.hd2Source().isEmpty() || (base != null && base.has("hd2Source"))) {
            json.addProperty("hd2Source", def.hd2Source());
        }
        return json;
    }

    /**
     * Removes incremental overlay file(s) and reloads from packaged defaults + remaining overlays.
     * Only deletes {@code .json} overlay files inside {@link #CONFIG_DIR} (never recursive, never .bak).
     *
     * @param gunSpec {@code "all"} to clear all weapon overlays, or a gun id / path such as {@code zeta:ac7} or {@code ac7}
     * @return true on success
     */
    public static boolean resetOverlay(String gunSpec) {
        try {
            if (gunSpec == null || gunSpec.equalsIgnoreCase("all")) {
                if (Files.isDirectory(CONFIG_DIR)) {
                    try (Stream<Path> files = Files.list(CONFIG_DIR)) {
                        for (Path p : files.filter(p -> p.getFileName().toString().endsWith(".json")
                                && Files.isRegularFile(p)).toList()) {
                            Files.deleteIfExists(p);
                        }
                    }
                }
                reloadOverlay();
                return true;
            }
            ResourceLocation targetId = null;
            if (gunSpec.contains(":")) {
                targetId = ResourceLocation.tryParse(gunSpec);
            } else {
                for (ResourceLocation id : BY_GUN.keySet()) {
                    if (id.getPath().equals(gunSpec)) {
                        targetId = id;
                        break;
                    }
                }
                if (targetId == null) {
                    targetId = ResourceLocation.tryParse("zeta:" + gunSpec);
                }
            }
            if (targetId == null) {
                return false;
            }
            Files.deleteIfExists(CONFIG_DIR.resolve(WeaponConfigDelta.fileNameFor(targetId.toString())));
            reloadOverlay();
            return true;
        } catch (Exception e) {
            HD2Weapons.logger().error("[HD2Weapons] failed to reset overlay {}", gunSpec, e);
            return false;
        }
    }

    // ------------------------------------------------------------------ queries

    public static Optional<HD2WeaponDefinition> get(ResourceLocation gunId) {
        return Optional.ofNullable(gunId == null ? null : BY_GUN.get(gunId));
    }

    /** Snapshot of every known definition, sorted by gun id. */
    public static List<HD2WeaponDefinition> all() {
        List<HD2WeaponDefinition> out = new ArrayList<>(BY_GUN.values());
        out.sort((a, b) -> a.gunId().toString().compareTo(b.gunId().toString()));
        return out;
    }

    /** Resolves a gun id from a loose string: {@code ar61}, {@code zeta:ar61}. */
    public static Optional<HD2WeaponDefinition> find(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        ResourceLocation id = raw.contains(":")
                ? ResourceLocation.tryParse(raw)
                : ResourceLocation.fromNamespaceAndPath("zeta", raw);
        // Brigadier's word argument accepts bare paths. Keep legacy ZETA priority.
        return raw.contains(":") ? get(id)
                : get(id).or(() -> get(ResourceLocation.fromNamespaceAndPath("tacz", raw)));
    }

    /** APHE shaped-charge bonus against the durable fraction. */
    private static final float APHE_DURABLE_BONUS = 1.5f;

    /**
     * Guns that actually have selectable ammunition modes.
     * <p>
     * The mode is per-player, but that must not mean per-everything: without this set
     * the FLAK fuse armed for ANY weapon the player happened to be holding, so every gun
     * in the game started throwing proximity bursts. A weapon only participates in the
     * ammo-mode system if it is listed here.
     */
    /**
     * True when this gun has APHE / FLAK modes at all. Delegates to {@link AmmoModeState#supports}
     * so there is a single table source ({@code data/hd2weapons/gameplay_tables.json}, D11=A).
     */
    public static boolean supportsAmmoModes(ResourceLocation gunId) {
        return com.myhd2.hd2weapons.ammo.AmmoModeState.supports(gunId);
    }

    /**
     * Armour penetration for a specific shooter, accounting for their ammo mode.
     * <p>
     * FLAK trades penetration for the proximity fuse: the round has to carry a fuze and
     * a fragment payload, so it cannot also be the best armour-piercing option. Without
     * this the two modes would differ only in the fuse and there would be no reason to
     * ever pick APHE.
     * <p>
     * Weapons without ammo modes are returned untouched - the player's selected mode
     * must not silently change how an unrelated gun behaves.
     *
     * @param shooter player UUID, or null for the default (APHE) behaviour
     */
    public static int effectivePenetration(ResourceLocation gunId, java.util.UUID shooter) {
        HD2WeaponDefinition def = get(gunId).orElse(null);
        if (def == null) {
            return 0;
        }
        if (supportsAmmoModes(gunId)
                && com.myhd2.hd2weapons.ammo.AmmoModeState.get(shooter)
                        == com.myhd2.hd2weapons.ammo.AmmoMode.FLAK) {
            return Math.max(0, def.penetration() - 1);
        }
        return def.penetration();
    }

    /**
     * Standard damage for a specific shooter.
     * <p>
     * Returns 0 when the weapon has no HD2 override - the caller must then keep TaCZ's
     * own damage rather than zeroing it.
     */
    public static float effectiveStandardDamage(ResourceLocation gunId, java.util.UUID shooter) {
        HD2WeaponDefinition def = get(gunId).orElse(null);
        return def == null ? 0.0f : def.standardDamage();
    }

    /**
     * Durable damage for a specific shooter, accounting for their ammo mode.
     * <p>
     * APHE is the anti-armour round: it carries a shaped charge, so its durable damage
     * is boosted while FLAK keeps the plain value. This is what makes APHE the answer to
     * a Warrior's AV3 body while FLAK is the answer to a swarm.
     */
    public static float effectiveDurableDamage(ResourceLocation gunId,
                                               java.util.UUID shooter) {
        HD2WeaponDefinition def = get(gunId).orElse(null);
        if (def == null) {
            return 0.0f;
        }
        if (!supportsAmmoModes(gunId)) {
            return def.durableDamage();
        }
        if (com.myhd2.hd2weapons.ammo.AmmoModeState.get(shooter)
                == com.myhd2.hd2weapons.ammo.AmmoMode.FLAK) {
            return def.durableDamage();
        }
        return def.durableDamage() * APHE_DURABLE_BONUS;
    }

    /**
     * Runs the GunPack's own {@code damage} script modifier over an HD2 value.
     * <p>
     * TaCZ gun scripts can rewrite gun properties at fire time through
     * {@code IGun#modifyProperty}. The Railgun's script is the reason this exists: it
     * multiplies {@code damage} by up to <b>x2.5</b> while the trigger is held, which is
     * how a 600-damage safe shot becomes a 1500-damage overcharged one.
     * <p>
     * When HD2 overrides a weapon's damage with a flat number, that multiplier was
     * silently discarded - charging the Railgun did nothing to its damage, so a fully
     * charged shot still hit for the safe-mode value. Feeding our number through the same
     * hook restores it without hardcoding any gunpack-specific maths here.
     * <p>
     * Only called for weapons with {@code gunpackScaling} set, so the rest of the pack
     * keeps its exact tuned numbers. Any failure returns {@code value} unchanged: a broken
     * or missing script must never make a gun do nothing.
     *
     * @param shooter the player who fired
     * @param gunId   the gun that fired, used to pick the right hand
     * @param value   the HD2 damage to scale
     * @return the script-adjusted value, or {@code value} when no script applies
     */
    public static float applyGunpackDamageScaling(
            net.minecraft.world.entity.LivingEntity shooter,
            ResourceLocation gunId, float value) {
        return applyGunpackProperty(shooter, gunId, "damage", value);
    }

    /**
     * Runs the GunPack's script modifier for one property over an HD2 value.
     * <p>
     * Generalised from the damage-only version because the same trap catches more than
     * damage. The GR-8's script is a whole ammo-type system - it rewrites
     * {@code explosion_damage} (0/80/100/200) and {@code explosion_radius} (3/4/6/8/24)
     * depending on which round is loaded, and the Plasma weapons do the same for their
     * charge state. Overriding those with a flat number silently deletes the weapon's
     * entire ammunition mechanic: the player switches rounds and nothing changes.
     * <p>
     * Only called for weapons with {@code gunpackScaling} set. Any failure returns
     * {@code value} unchanged - a broken or missing script must never zero a gun's damage
     * or turn its blast into nothing.
     *
     * @param shooter  the player who fired
     * @param gunId    the gun that fired, used to pick the right hand
     * @param property the script property id: "damage", "explosion_damage",
     *                 "explosion_radius", "ammo_speed", ...
     * @param value    the HD2 value to scale
     * @return the script-adjusted value, or {@code value} when no script applies
     */
    public static float applyGunpackProperty(
            net.minecraft.world.entity.LivingEntity shooter,
            ResourceLocation gunId, String property, float value) {
        if (shooter == null || gunId == null) {
            return value;
        }
        try {
            com.tacz.guns.api.entity.IGunOperator operator =
                    com.tacz.guns.api.entity.IGunOperator.fromLivingEntity(shooter);
            if (operator == null) {
                return value;
            }
            for (net.minecraft.world.InteractionHand hand
                    : net.minecraft.world.InteractionHand.values()) {
                net.minecraft.world.item.ItemStack stack = shooter.getItemInHand(hand);
                if (stack.isEmpty()
                        || !(stack.getItem() instanceof com.tacz.guns.api.item.IGun gun)) {
                    continue;
                }
                if (!gunId.equals(gun.getGunId(stack))) {
                    continue;
                }
                // explode_enabled is a Boolean property in TaCZ. Passing 0.0f/1.0f through
                // the Float overload would throw, so it is translated here.
                Float scaled;
                if ("explode_enabled".equals(property)) {
                    Boolean on = gun.modifyProperty(operator.getDataHolder(), stack, shooter,
                            property, Boolean.class, value > 0.0F);
                    scaled = on == null ? null : (on ? 1.0F : 0.0F);
                } else {
                    scaled = gun.modifyProperty(operator.getDataHolder(), stack, shooter,
                            property, Float.class, value);
                }
                if (scaled != null && scaled != value) {
                    HD2Weapons.logger().info(
                            "[HD2Weapons] gunpack script scaled {} {} {} -> {}",
                            gunId, property, value, scaled);
                }
                // A script may legitimately return 0 (the GR-8's shard round has no blast at
                // all), so 0 is honoured for explosions. Damage is different: a gun that
                // deals no damage is always a bug, so that keeps the floor.
                if (scaled == null) {
                    return value;
                }
                if ("damage".equals(property) && scaled <= 0.0F) {
                    return value;
                }
                return scaled;
            }
        } catch (Throwable t) {
            // Lua errors, API drift, a gun without heat data - never let it zero a shot.
            HD2Weapons.logger().warn(
                    "[HD2Weapons] gunpack {} scaling failed for {}, using {}", property, gunId,
                    value, t);
        }
        return value;
    }

    public static int size() {
        return BY_GUN.size();
    }
}
