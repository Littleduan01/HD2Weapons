package com.myhd2.hd2weapons.combat;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;

/**
 * Who to credit for a kill that the round itself cannot report.
 *
 * <p><b>Why this exists.</b> TaCZ attributes a kill inside
 * {@code EntityKineticBullet#onHitEntity}: after the {@code Pre} event it asks
 * {@code isDeadOrDying()} and, if the answer is yes, posts {@code EntityKillByGunEvent} and
 * sends {@code ServerMessageGunKill} - which is what the kill counter, the kill sound and
 * the crosshair hitmarker all listen to. A round that hits a creature directly therefore
 * needs nothing from us.
 *
 * <p>An <b>explosion</b> has no such moment. The blast is a separate entity that detonates a
 * tick later, its victim dies inside {@code LivingIncomingDamageEvent}, and by the time
 * anything could ask "did that kill?" the only remaining evidence is a corpse - the damage
 * source is already gone ({@code TerminidEntity#killFromDamage} re-raises the death as
 * {@code damageSources().generic()}, so {@code LivingDeathEvent} cannot tell you either).
 * The blast has to carry the answer with it, and that is this record.
 *
 * <p><b>Deliberately not "the bullet".</b> Storing the bullet entity would not work: for a
 * terrain hit TaCZ discards the round in the same call that arms the blast, and the blast
 * detonates on the next tick. By then the reference is dead and the client has already
 * forgotten the entity. What survives is the pair of ids - the gun, which is what the
 * counter needs, and the round's entity id, which is only ever used to let the client
 * resolve a bullet that may or may not still exist.
 *
 * @param gunId        the weapon to credit; null means "unattributed"
 * @param gunDisplayId the skin whose kill sound plays; never null when {@code gunId} is set,
 *                     because the packet writes it as a resource location
 * @param bulletId     the round's entity id, or 0 when there was no round
 */
public record KillCredit(ResourceLocation gunId, ResourceLocation gunDisplayId, int bulletId) {

    /**
     * No attribution. A blast armed by something that is not a weapon at all - a debug
     * command, a scripted event - carries this, and {@link KillFeed} then stays silent
     * rather than inventing a kill for a weapon that was never fired.
     */
    public static final KillCredit NONE = new KillCredit(null, null, 0);

    /**
     * Credit for a TaCZ round, or {@link #NONE} when the entity is not one.
     *
     * <p>Tolerant on purpose. The callers are damage handlers that run for every explosive
     * weapon in the game, including ones with no HD2 definition, and they must not have to
     * care whether the round was a TaCZ bullet or something else entirely.
     */
    public static KillCredit of(Entity bullet) {
        if (bullet instanceof com.tacz.guns.entity.EntityKineticBullet round) {
            ResourceLocation gunId = round.getGunId();
            if (gunId != null) {
                ResourceLocation display = round.getGunDisplayId();
                return new KillCredit(gunId, display == null ? gunId : display, round.getId());
            }
        }
        return NONE;
    }

    /**
     * Credit for a source with no round - a stratagem, a call-down, anything that is a
     * weapon in the player's hands but not a projectile.
     *
     * <p>This is the entry point the orbital stratagems will use. The gun id does not have
     * to name a real GunPack weapon: the kill counter only compares it against the held
     * item and the sound lookup is an {@code ifPresent}, so a synthetic id such as
     * {@code hd2weapons:stratagem/orbital_railcannon} counts the kill and simply plays no
     * weapon sound.
     */
    public static KillCredit of(ResourceLocation gunId, ResourceLocation gunDisplayId) {
        if (gunId == null) {
            return NONE;
        }
        return new KillCredit(gunId, gunDisplayId == null ? gunId : gunDisplayId, 0);
    }

    /** True when there is nothing to credit, so the caller can skip the whole report. */
    public boolean isEmpty() {
        return gunId == null;
    }
}
