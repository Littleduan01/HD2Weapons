package com.myhd2.hd2weapons.combat;

import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Exact ResourceLocation-to-preset and visual family mapping for .
 * All primary explosion visuals are rendered by our original GLSL 3D VFX system in
 * {@code BlastVfxClient}, driven 1:1 by authoritative server {@code innerRadius} and
 * {@code outerRadius}.
 */
public enum BlastPreset {
    NEUTRAL(Family.GRENADE_HE, false, 0xFFE0A0, false),

    // F1: Orbital heavy artillery (OPS & 380mm with drifting ash fallout)
    OPS(Family.ORBITAL_HEAVY, true, 0xFFF2C8, false),
    BARRAGE_380(Family.ORBITAL_HEAVY, true, 0xFFAA3C, false),

    // F2: Orbital napalm incendiary
    NAPALM(Family.ORBITAL_NAPALM, true, 0xFF4214, false),

    // F5: Shared grenade / HE launcher family
    AR21_GL(Family.GRENADE_HE, false, 0xFFD98A, false),
    GL21(Family.GRENADE_HE, false, 0xFF8C2A, false),
    GP31(Family.GRENADE_HE, false, 0xFF8424, false),
    CROSSBOW(Family.GRENADE_HE, false, 0xFFB85C, false),
    GRENADE_FRAG(Family.GRENADE_HE, false, 0xFF9030, false),
    GRENADE_IMPACT(Family.GRENADE_HE, false, 0xFF7A28, false),

    // F4: Shaped-charge Anti-Tank (HEAT jet & spall)
    RPG7_HEAT(Family.SHAPED_CHARGE_AT, false, 0xFFE8A4, false),
    GR8(Family.SHAPED_CHARGE_AT, false, 0xFFF0C4, false),
    AC7_APHE(Family.SHAPED_CHARGE_AT, false, 0xFFE088, false),

    // F6: Airburst / Flak
    AC7_FLAK(Family.AIRBURST_FLAK, false, 0xE6E0D0, true),
    RL77_BURST(Family.AIRBURST_FLAK, false, 0xFF9A3C, true),

    // F3: Heavy Demolition / Tactical Mini-Nuke
    EAT411(Family.HEAVY_DEMOLITION, true, 0xFFC060, false),
    ULTIMATUM(Family.HEAVY_DEMOLITION, true, 0xFFE8A8, false),

    // F7: Dedicated Cobalt-Blue Energy Plasma, Golden-Yellow Heavy Laser, & Corrosive Gas
    PLAS1(Family.ENERGY_PLASMA, false, 0x2482FF, false),
    PLAS101(Family.ENERGY_PLASMA, false, 0x1E78FF, false),
    PLAS45(Family.ENERGY_PLASMA, false, 0x3A64FF, false),
    SG8P(Family.ENERGY_PLASMA, false, 0x1874FF, true),
    QUASAR(Family.LASER_HEAVY, false, 0xFFE038, false),
    S11(Family.CORROSIVE_GAS, false, 0xA8D94A, false),
    PELICAN_CANNON(Family.SHAPED_CHARGE_AT, false, 0xFFE696, false);

    public enum Family {
        ORBITAL_HEAVY,
        ORBITAL_NAPALM,
        HEAVY_DEMOLITION,
        SHAPED_CHARGE_AT,
        GRENADE_HE,
        AIRBURST_FLAK,
        ENERGY_PLASMA,
        LASER_HEAVY,
        CORROSIVE_GAS
    }

    public final Family family;
    public final boolean heavy;
    public final int colorRgb;
    public final boolean defaultAirburst;

    BlastPreset(Family family, boolean heavy, int colorRgb, boolean defaultAirburst) {
        this.family = family;
        this.heavy = heavy;
        this.colorRgb = colorRgb;
        this.defaultAirburst = defaultAirburst;
    }

    public boolean isOrbital() {
        return this == OPS || this == BARRAGE_380 || this == NAPALM;
    }

    public static BlastPreset byOrdinal(int ord) {
        BlastPreset[] all = values();
        return (ord >= 0 && ord < all.length) ? all[ord] : NEUTRAL;
    }

    private static final Map<String, BlastPreset> EXACT = Map.ofEntries(
            // Stratagems & synthetic credit IDs (both bare and stratagem/ prefixed)
            Map.entry("hd2weapons:orbital_precision_strike", OPS),
            Map.entry("hd2weapons:orbital_precision", OPS),
            Map.entry("hd2weapons:stratagem/orbital_precision_strike", OPS),
            Map.entry("hd2weapons:orbital_380mm_he_barrage", BARRAGE_380),
            Map.entry("hd2weapons:stratagem/orbital_380mm_he_barrage", BARRAGE_380),
            Map.entry("hd2weapons:orbital_napalm_barrage", NAPALM),
            Map.entry("hd2weapons:orbital_napalm", NAPALM),
            Map.entry("hd2weapons:stratagem/orbital_napalm_barrage", NAPALM),

            // W01-W15 exact IDs
            Map.entry("zeta:ar21", AR21_GL),
            Map.entry("zeta:gl21", GL21),
            Map.entry("zeta:gp31", GP31),
            Map.entry("zeta:crossbow", CROSSBOW),
            Map.entry("zeta:ac7", AC7_APHE),
            Map.entry("zeta:gr8", GR8),
            Map.entry("zeta:eat411", EAT411),
            Map.entry("zeta:ultimatum", ULTIMATUM),
            Map.entry("zeta:rl77", RL77_BURST),
            Map.entry("zeta:plas_1", PLAS1),
            Map.entry("zeta:plas101", PLAS101),
            Map.entry("zeta:plas45", PLAS45),
            Map.entry("zeta:sg8p", SG8P),
            Map.entry("zeta:quasar", QUASAR),
            Map.entry("zeta:s11", S11),

            // TaCZ weapons: M320 shares grenade launcher family; RPG-7 uses dedicated HEAT shaped-charge preset
            Map.entry("tacz:m320", GL21),
            Map.entry("tacz:rpg7", RPG7_HEAT),

            // Mission grenades (share GRENADE_HE family) & Pelican-1 nose autocannon
            Map.entry("hd2mission:frag_grenade", GRENADE_FRAG),
            Map.entry("hd2mission:impact_grenade", GRENADE_IMPACT),
            Map.entry("hd2mission:grenade_frag", GRENADE_FRAG),
            Map.entry("hd2mission:grenade_impact", GRENADE_IMPACT),
            Map.entry("hd2mission:pelican_cannon", PELICAN_CANNON)
    );

    private static final Set<String> UNKNOWN_LOGGED = ConcurrentHashMap.newKeySet();

    public static BlastPreset forId(ResourceLocation id, boolean flakMode) {
        if (id == null) return NEUTRAL;
        String key = id.toString();
        BlastPreset preset = EXACT.get(key);
        if (preset == null) {
            if (UNKNOWN_LOGGED.size() < 64 && UNKNOWN_LOGGED.add(key)) {
                com.myhd2.hd2weapons.HD2Weapons.logger().warn(
                        "[HD2Weapons] BlastPreset fallback to NEUTRAL for unmapped id: {}", key);
            }
            return NEUTRAL;
        }
        if (flakMode && preset == AC7_APHE) {
            return AC7_FLAK;
        }
        return preset;
    }

    /** Camera shake peak in degrees (hard cap 0.9°). */
    public static float shakePowerForStratagem(ResourceLocation id) {
        if (id == null) return 0.5F;
        return switch (forId(id, false)) {
            case OPS -> 0.70F / 0.90F;
            case BARRAGE_380 -> 0.50F / 0.90F;
            case NAPALM -> 0.25F / 0.90F;
            default -> 0.45F;
        };
    }

    /** Weapon camera shake peak (normalized to 0.9° cap). Plasma/gas = 0; Quasar = crisp AT recoil pulse. */
    public float weaponShakePower() {
        return switch (this) {
            case PLAS1, PLAS101, PLAS45, SG8P, S11 -> 0.0F;
            case QUASAR -> 0.24F / 0.90F;
            case EAT411 -> 0.45F / 0.90F;
            case ULTIMATUM -> 0.60F / 0.90F;
            case RPG7_HEAT -> 0.30F / 0.90F;
            case GR8 -> 0.28F / 0.90F;
            case RL77_BURST -> 0.20F / 0.90F;
            case AR21_GL, GL21, GP31, GRENADE_FRAG, GRENADE_IMPACT -> 0.12F / 0.90F;
            case AC7_APHE, AC7_FLAK, CROSSBOW, PELICAN_CANNON -> 0.08F / 0.90F;
            default -> 0.0F;
        };
    }
}
