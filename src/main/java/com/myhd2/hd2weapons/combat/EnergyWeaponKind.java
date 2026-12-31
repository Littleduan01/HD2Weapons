package com.myhd2.hd2weapons.combat;

import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/**
 * Energy weapon visual taxonomy for custom GLSL blue plasma & golden-yellow laser VFX.
 */
public enum EnergyWeaponKind {
    // Dedicated Cobalt-Blue Plasma Weapons
    PLAS_SCORCHER(Category.PLASMA, 0.16F, 0.60F, 1.00F, 0.048F, 0.15F, true),
    PLAS_PURIFIER(Category.PLASMA, 0.14F, 0.56F, 1.00F, 0.056F, 0.18F, true),
    PLAS_EPOCH(Category.PLASMA, 0.24F, 0.44F, 1.00F, 0.095F, 0.28F, true),
    PLAS_PUNISHER(Category.PLASMA, 0.12F, 0.58F, 1.00F, 0.080F, 0.25F, true),

    // Dedicated Golden-Yellow Laser Weapons
    LASER_SCYTHE(Category.LASER_BEAM, 1.00F, 0.90F, 0.16F, 0.052F, 0.00F, false),
    LASER_CANNON(Category.LASER_BEAM, 1.00F, 0.80F, 0.10F, 0.105F, 0.00F, false),
    LASER_SICKLE(Category.LASER_PULSE, 1.00F, 0.92F, 0.20F, 0.044F, 0.00F, false),
    LASER_TRIDENT(Category.LASER_PULSE, 1.00F, 0.88F, 0.16F, 0.042F, 0.00F, false),
    LASER_TALON(Category.LASER_PULSE, 1.00F, 0.84F, 0.12F, 0.064F, 0.00F, false),
    LASER_QUASAR(Category.LASER_HEAVY, 1.00F, 0.86F, 0.14F, 0.185F, 0.34F, true);

    public enum Category {
        PLASMA,
        LASER_BEAM,
        LASER_PULSE,
        LASER_HEAVY
    }

    public final Category category;
    public final float r;
    public final float g;
    public final float b;
    public final float beamRadius;
    public final float orbRadius;
    public final boolean inFlightOrb;

    EnergyWeaponKind(Category category, float r, float g, float b,
                     float beamRadius, float orbRadius, boolean inFlightOrb) {
        this.category = category;
        this.r = r;
        this.g = g;
        this.b = b;
        this.beamRadius = beamRadius;
        this.orbRadius = orbRadius;
        this.inFlightOrb = inFlightOrb;
    }

    public boolean isLaser() {
        return category != Category.PLASMA;
    }

    public boolean isContinuousBeam() {
        return category == Category.LASER_BEAM;
    }

    public static EnergyWeaponKind byOrdinal(int ord) {
        EnergyWeaponKind[] all = values();
        return (ord >= 0 && ord < all.length) ? all[ord] : null;
    }

    private static final Map<ResourceLocation, EnergyWeaponKind> BY_GUN = Map.ofEntries(
            Map.entry(ResourceLocation.parse("zeta:plas_1"), PLAS_SCORCHER),
            Map.entry(ResourceLocation.parse("zeta:plas101"), PLAS_PURIFIER),
            Map.entry(ResourceLocation.parse("zeta:plas45"), PLAS_EPOCH),
            Map.entry(ResourceLocation.parse("zeta:sg8p"), PLAS_PUNISHER),
            Map.entry(ResourceLocation.parse("zeta:las_5"), LASER_SCYTHE),
            Map.entry(ResourceLocation.parse("zeta:las98"), LASER_CANNON),
            Map.entry(ResourceLocation.parse("zeta:las_16"), LASER_SICKLE),
            Map.entry(ResourceLocation.parse("zeta:las13"), LASER_TRIDENT),
            Map.entry(ResourceLocation.parse("zeta:las58"), LASER_TALON),
            Map.entry(ResourceLocation.parse("zeta:quasar"), LASER_QUASAR)
    );

    public static EnergyWeaponKind forId(ResourceLocation gunId) {
        return gunId == null ? null : BY_GUN.get(gunId);
    }
}
