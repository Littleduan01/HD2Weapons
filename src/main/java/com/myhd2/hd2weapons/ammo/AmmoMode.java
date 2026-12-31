package com.myhd2.hd2weapons.ammo;

/**
 * Selectable ammunition modes for HD2 weapons that have more than one.
 * <p>
 * TaCZ itself has no concept of this - its {@code FireMode} only covers semi / auto /
 * burst, which is about HOW the trigger behaves, not WHAT comes out of the barrel. So
 * the mode lives here and is applied by HD2Weapons on top of the TaCZ data.
 * <p>
 * Kept per-player rather than per-gun: the mode is a property of what the Helldiver
 * loaded, and re-selecting it every time the gun is swapped would be tedious.
 */
public enum AmmoMode {

    /** Standard high-explosive: the AC7's default single-projectile behaviour. */
    APHE,

    /**
     * Anti-air proximity fuse.
     * <p>
     * The round detonates when a Terminid comes within the fuse radius instead of on
     * contact, throwing a ring of fragments. Trading direct-hit damage for area denial.
     */
    FLAK;

    public AmmoMode next() {
        return this == APHE ? FLAK : APHE;
    }

    /** Display key for the action bar message. */
    public String translationKey() {
        return "hd2weapons.ammo." + name().toLowerCase(java.util.Locale.ROOT);
    }
}
