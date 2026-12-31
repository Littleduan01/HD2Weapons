package com.myhd2.hd2weapons.combat;

/**
 * A damage dealer that knows which weapon - or stratagem - should be credited for a kill.
 *
 * <p>The counterpart to {@link KillCredit}. The Terminid damage pipeline sees area damage
 * only as a {@code DamageSource}, and the one thing a {@code DamageSource} does carry that
 * survives the trip is its direct entity. So the question "which weapon did this" is asked
 * of that entity, and any entity that can answer implements this.
 *
 * <p>Implemented by {@link BlastEntity} (every HD2 explosion, including a stratagem's) and
 * {@link ShrapnelEntity} (FLAK fragments). A future orbital stratagem gets kill attribution
 * for free by delivering its damage through a {@code BlastEntity} armed with
 * {@link BlastEntity#armCredited} - no change to the enemy side, and no new branch in
 * {@code AreaDamageHandler}.
 */
public interface KillCreditSource {

    /**
     * The weapon to credit for a kill this entity causes, or {@link KillCredit#NONE}.
     * Never null.
     */
    KillCredit killCredit();
}
