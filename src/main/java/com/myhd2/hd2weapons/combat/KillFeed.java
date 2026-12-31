package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import com.tacz.guns.api.event.common.EntityKillByGunEvent;
import com.tacz.guns.network.NetworkHandler;
import com.tacz.guns.network.message.event.ServerMessageGunKill;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.fml.LogicalSide;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Reports a kill to TaCZ's kill feed.
 *
 * <p><b>The problem.</b> TaCZ's kill counter ({@code KillAmountOverlay}), kill sound and
 * crosshair hitmarker are all driven by {@code EntityKillByGunEvent} on the CLIENT, which is
 * delivered by {@code ServerMessageGunKill}. TaCZ emits both itself - but only from
 * {@code EntityKineticBullet#onHitEntity}, and only for the entity that round directly hit.
 * Reported as "the kill count does not show the ones our explosions killed".
 *
 * <p><b>Why our explosions are invisible to it.</b> The blast is a different entity that
 * detonates a tick later, and the creature dies inside the Terminid pipeline, not inside any
 * bullet's hit handling. There is no round left to notice. The information has to be carried
 * on the blast (see {@link KillCredit}) and reported from the one place that can see both the
 * blast and the death.
 *
 * <p><b>Why this is not a TaCZ patch.</b> Everything it needs is public: the event, the
 * packet and {@code NetworkHandler.sendToDimension}. Building the notification here instead
 * of adding a hook on the TaCZ side keeps the fork's patch surface as small as it is - and
 * this is a plain re-statement of what {@code EntityKineticBullet} already does two lines
 * above its own call, so the two cannot drift without the compiler noticing the signature.
 *
 * <p><b>What it deliberately does not do.</b> It does not deduplicate. A kill must be
 * reported exactly once, and the caller is responsible for that: {@code AreaDamageHandler}
 * calls this only after the pipeline reports the creature dying, and the pipeline refuses to
 * run again for an entity that is already dying. Reporting from a "did it die this tick"
 * poll instead would count every corpse twice.
 */
public final class KillFeed {

    private KillFeed() {
    }

    /**
     * Tells every client in the dimension that {@code killed} was killed by {@code credit}.
     *
     * @param killed   the creature that died
     * @param attacker the player to credit; a null attacker is dropped, because the client
     *                 compares it against the local player and a null one would attribute
     *                 the kill to nobody in particular
     * @param credit   the weapon, or {@link KillCredit#NONE}
     * @param damage   the damage figure the counter shows; the blast's own amount
     * @param headshot explosions cannot headshot, so this is normally false
     */
    public static void report(ServerLevel level, LivingEntity killed, LivingEntity attacker,
                              KillCredit credit, float damage, boolean headshot) {
        if (level == null || level.isClientSide() || killed == null || attacker == null) {
            return;
        }
        if (credit == null || credit.isEmpty()) {
            return;
        }
        ResourceLocation gunId = credit.gunId();
        ResourceLocation displayId = credit.gunDisplayId();

        // Same pair TaCZ posts, in the same order. The server-side event is for other mods
        // and KubeJS scripts; the packet is what actually moves the counter.
        NeoForge.EVENT_BUS.post(new EntityKillByGunEvent(null, killed, attacker, gunId,
                displayId, damage, null, headshot, 1.0F, LogicalSide.SERVER));
        NetworkHandler.sendToDimension(new ServerMessageGunKill(credit.bulletId(),
                killed.getId(), attacker.getId(), gunId, displayId, damage, headshot, 1.0F),
                killed);

        HD2Weapons.logger().debug(
                "[HD2Weapons] kill credited: {} -> {} (dmg={} bullet={})",
                gunId, killed.getType(), damage, credit.bulletId());
    }
}
