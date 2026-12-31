package com.myhd2.hd2weapons.data;

import net.minecraft.resources.ResourceLocation;

/**
 * HD2 specific weapon metadata.
 * <p>
 * This lives OUTSIDE the TaCZ GunPack on purpose: the vendor pack
 * (ZETA / CC BY-NC-ND 4.0) must stay untouched, so every HD2 only value is
 * keyed by the TaCZ gun id instead of being injected into the gun JSON.
 *
 * @param gunId                  TaCZ gun id this describes
 * @param displayName            human readable name shown by {@code /hd2weapon list}
 *                               and the local editor. Purely cosmetic.
 * @param standardDamage         HD2 "Standard Damage" - the damage a round does to a
 *                               body part's non-durable fraction. {@code 0} means
 *                               "no HD2 override": TaCZ's own gun JSON damage is used
 *                               unchanged. Weapons that exist in the pack but not in
 *                               HD2 (e.g. CQC-30, which is a melee baton in HD2 and
 *                               has no ranged damage figure) stay at 0 rather than
 *                               being given an invented number.
 * @param penetration            HD2 armor penetration value (AP)
 * @param durableDamage          HD2 "Durable Damage" - the damage used against a body
 *                               part's durable fraction. In HD2 this is always lower
 *                               than standard damage (e.g. 95 standard / 23 durable),
 *                               which is what makes heavily armoured and "squishy"
 *                               parts resistant to small arms.
 * @param armorDamageMultiplier  legacy per-weapon armour multiplier
 * @param limbDamageMultiplier   legacy per-weapon limb multiplier
 * @param stagger                stagger force applied on hit
 * @param impactExplosionDamage  HD2 "explosion damage on impact" - the second damage
 *                               component of a shell that bursts where it lands (the
 *                               AC-8 Autocannon is 325 direct + 150 explosion; the
 *                               CB-9 crossbow is 270 bolt + 350 explosion). {@code 0}
 *                               means the round is a pure kinetic impact and does not
 *                               explode at all. This is NOT the FLAK proximity burst -
 *                               that is a separate, ammo-mode driven behaviour.
 * @param impactExplosionRadius  blast radius for the above, in blocks
 * @param gunpackBlastGate       true = the GunPack script decides <b>per mode</b> whether
 *                               this weapon's round explodes at all, so ask it before
 *                               arming a blast. Needed for the mode-selector weapons:
 *                               AR/GL-21 returns a blast only in BURST (grenade) mode and
 *                               otherwise passes the original straight through - with a
 *                               flat HD2 explosion value that made the RIFLE mode explode
 *                               on every hit. Pure scalers (Railgun charge, Plasma
 *                               overcharge) leave this false: they scale a blast that is
 *                               always there, so gating them would delete it.
 * @param gunpackScaling         true = let the GunPack's own Lua script scale the HD2
 *                               damage, exactly as it scales TaCZ's own value.
 *                               <p>
 *                               Needed for the Railgun: its script multiplies {@code damage}
 *                               by up to <b>x2.5</b> while the trigger is held
 *                               (600 -> 1500 in HD2 terms). A flat HD2 override silently
 *                               threw that multiplier away, so charging the gun did
 *                               nothing - a fully charged shot hit for the safe-mode
 *                               value and a claw shot survived with 10 HP.
 *                               <p>
 *                               Off by default: only weapons whose GunPack script
 *                               meaningfully rewrites {@code damage} should opt in, so
 *                               the 45 already-tuned weapons keep their exact numbers.
 * @param hd2Source              free text recording where the numbers came from
 *                               (e.g. "HD2 AC-8 Autocannon, direct hit"). Shown by the
 *                               editor so a tuned value can always be traced back.
 * @param impactExplosionInnerRadius full-damage radius of the blast, in blocks.
 *                               <b>{@code <= 0} means "not specified"</b> and
 *                               {@link #effectiveInnerRadius} falls back to half the outer
 *                               radius. See that method for why the fallback is not the
 *                               same thing as the real HD2 value.
 * @param demolitionForce        HD2 "Demolition Force" - the number that decides whether
 *                               this weapon's blast can open a bug hole (ADR-008). It is a
 *                               stat of its own: the wiki states plainly that armour
 *                               penetration is <b>irrelevant</b> to the check, and so is
 *                               damage, so it can be derived from neither
 *                               {@code penetration} nor {@code impactExplosionDamage}.
 *                               The wiki's scale runs 10..60 and our verified values are
 *                               20 (R-36 / CB-9 / Railgun), 30 (GL-21 / GP-31 / AC-8 / GR-8 /
 *                               Quasar) and 40 (GP-20 Ultimatum / EAT-411 Leveller).
 *                               <b>{@code 0} means "not declared"</b>, exactly like
 *                               {@link #impactExplosionPenetration}: the arming call site
 *                               falls back to
 *                               {@code BlastEntity.DEFAULT_DEMOLITION_FORCE} (30), which is
 *                               the value the wiki gives a grenade. An undeclared weapon is
 *                               therefore assumed to be a grenade - it can open a bug hole
 *                               from inside (threshold 20) but not from outside (40). See
 *                               ADR-008 sections 2.2.1 and 5.2.
 */
public record HD2WeaponDefinition(
        ResourceLocation gunId,
        String displayName,
        float standardDamage,
        int penetration,
        float durableDamage,
        float armorDamageMultiplier,
        float limbDamageMultiplier,
        float stagger,
        float impactExplosionDamage,
        float impactExplosionRadius,
        float impactExplosionInnerRadius,
        int impactExplosionPenetration,
        int demolitionForce,
        boolean gunpackBlastGate,
        boolean gunpackScaling,
        String hd2Source,
        WeaponSlot weaponSlot
) {
    public enum WeaponSlot {
        PRIMARY("主武器"), SECONDARY("副武器"), SUPPORT("支援武器"), UNSPECIFIED("");

        public final String label;

        WeaponSlot(String label) {
            this.label = label;
        }
    }


    /**
     * Fallback for a weapon with no HD2 data.
     * <p>
     * Durable damage defaults to 0: a weapon that has not been given HD2 numbers should
     * not accidentally be strong against armoured parts. Combined with the 0.65 band
     * this makes un-tuned weapons strictly weaker than tuned ones, which is the
     * intended direction.
     * <p>
     * {@code demolitionForce} is 0 here too - "not declared" - and the arming call site
     * resolves that to {@code BlastEntity.DEFAULT_DEMOLITION_FORCE} (30). 30 is the
     * conservative direction: an unknown weapon is assumed to be a grenade, which cannot
     * open a nest's shell (40) but does open its bore (20).
     */
    public static HD2WeaponDefinition defaults(ResourceLocation gunId) {
        return new HD2WeaponDefinition(gunId, gunId.getPath(), 0.0f, 0, 0.0f,
                1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 0.0f, 0, 0, false, false, "", WeaponSlot.UNSPECIFIED);
    }

    /**
     * Armour penetration of this weapon's IMPACT EXPLOSION, at the centre of the blast.
     * <p>
     * <b>Separate from {@link #penetration} on purpose (0005H section 40).</b> A round's
     * direct-hit penetration and its blast's penetration are different numbers in HD2, and
     * collapsing them into one field meant every explosion in the game was AP4. Section 42
     * forbids the tempting shortcut of silently defaulting this to {@code penetration}: a
     * weapon that has not been given a real blast AP keeps the legacy AP4 rather than
     * inheriting a value that was measured for a completely different interaction.
     *
     * @return {@code 0} when unknown - callers fall back to
     *         {@code BlastEntity.DEFAULT_PENETRATION}, the pre-0005H behaviour
     */
    public int explosionPenetration() {
        return impactExplosionPenetration;
    }

    /** True when this weapon carries an HD2 standard damage override. */
    public boolean overridesStandardDamage() {
        return standardDamage > 0.0f;
    }

    /** True when the round bursts where it lands. */
    public boolean explodesOnImpact() {
        return impactExplosionDamage > 0.0f && impactExplosionRadius > 0.0f;
    }

    /** Name to print in command output - never blank. */
    public String label() {
        return displayName == null || displayName.isBlank() ? gunId.toString() : displayName;
    }

    /**
     * The blast's full-damage radius, resolved against the outer radius.
     * <p>
     * <b>Why this is a method and not just a field.</b> HD2 ships {@code innerRadius} and
     * {@code outerRadius} as two INDEPENDENT numbers, and their ratio is not constant - across
     * the 14 weapons in {@code tools/hd2_data/explosions.json} it runs from <b>0.167</b>
     * ({@code zeta:ultimatum}, 2.0 / 12.0) to <b>0.767</b> ({@code zeta:plas45},
     * 2.3 / 3.0), and only 5 of the 14 happen to be 0.5.
     * <p>
     * The mod used to derive it as {@code radius * 0.5} unconditionally
     * ({@code BlastEntity.innerRadius()}), which made the full-damage zone <b>3x too large</b>
     * on the Ultimatum and <b>35% too small</b> on the Plas-45. The ratio is not a property of
     * explosions, it is a per-weapon number, so it has to come from the data.
     * <p>
     * The fallback stays {@code radius * 0.5} for weapons HD2 gives no data for (the S-11's
     * gas cloud, the FLAK fuze) and for a config that predates this field - those keep exactly
     * the behaviour they had, rather than silently getting a value nobody chose.
     */
    public float effectiveInnerRadius() {
        if (impactExplosionInnerRadius > 0.0F) {
            // Never let a bad config invert the rings - the inner ring is inside the outer one
            // by definition, and an inner > outer would make the falloff term negative.
            return Math.min(impactExplosionInnerRadius, impactExplosionRadius);
        }
        return impactExplosionRadius * 0.5F;
    }

    private HD2WeaponDefinition copy(float std, int pen, float dur, float expDmg,
                                     float expRadius, float expInner, int expPen,
                                     boolean scaling) {
        return new HD2WeaponDefinition(gunId, displayName, std, pen, dur,
                armorDamageMultiplier, limbDamageMultiplier, stagger,
                expDmg, expRadius, expInner, expPen, demolitionForce, gunpackBlastGate,
                scaling, hd2Source, weaponSlot);
    }

    /** Copy with the blast gate toggled, keeping everything else. */
    public HD2WeaponDefinition withGunpackBlastGate(boolean value) {
        return new HD2WeaponDefinition(gunId, displayName, standardDamage, penetration,
                durableDamage, armorDamageMultiplier, limbDamageMultiplier, stagger,
                impactExplosionDamage, impactExplosionRadius, impactExplosionInnerRadius,
                impactExplosionPenetration, demolitionForce, value, gunpackScaling,
                hd2Source, weaponSlot);
    }

    /** Copy with a new penetration, keeping everything else. Used by the set command. */
    public HD2WeaponDefinition withPenetration(int value) {
        return copy(standardDamage, value, durableDamage, impactExplosionDamage,
                impactExplosionRadius, impactExplosionInnerRadius,
                impactExplosionPenetration, gunpackScaling);
    }

    /** Copy with a new standard damage, keeping everything else. */
    public HD2WeaponDefinition withStandardDamage(float value) {
        return copy(value, penetration, durableDamage, impactExplosionDamage,
                impactExplosionRadius, impactExplosionInnerRadius,
                impactExplosionPenetration, gunpackScaling);
    }

    /** Copy with a new durable damage, keeping everything else. */
    public HD2WeaponDefinition withDurableDamage(float value) {
        return copy(standardDamage, penetration, value, impactExplosionDamage,
                impactExplosionRadius, impactExplosionInnerRadius,
                impactExplosionPenetration, gunpackScaling);
    }

    /** Copy with a new stagger force, keeping everything else. */
    public HD2WeaponDefinition withStagger(float value) {
        return new HD2WeaponDefinition(gunId, displayName, standardDamage, penetration,
                durableDamage, armorDamageMultiplier, limbDamageMultiplier, value,
                impactExplosionDamage, impactExplosionRadius, impactExplosionInnerRadius,
                impactExplosionPenetration, demolitionForce, gunpackBlastGate, gunpackScaling,
                hd2Source, weaponSlot);
    }

    /**
     * Copy with a new impact explosion, keeping everything else.
     * <p>
     * Clears the inner radius to "not specified" on purpose: the caller is setting a radius
     * the old inner value may no longer be inside, and silently keeping it would leave the two
     * rings inconsistent. The fallback recomputes it from the new outer radius instead.
     */
    public HD2WeaponDefinition withImpactExplosion(float damage, float radius) {
        return copy(standardDamage, penetration, durableDamage, damage, radius,
                0.0F, impactExplosionPenetration, gunpackScaling);
    }

    /** Copy with GunPack script scaling toggled, keeping everything else. */
    public HD2WeaponDefinition withGunpackScaling(boolean value) {
        return copy(standardDamage, penetration, durableDamage, impactExplosionDamage,
                impactExplosionRadius, impactExplosionInnerRadius,
                impactExplosionPenetration, value);
    }
}
