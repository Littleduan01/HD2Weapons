package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.registry.HD2WeaponParticles;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ExplosionEvent;

/**
 * Delivers the blast effect to players the normal channel drops.
 *
 * <h2>The limit this exists for</h2>
 *
 * <p>A TaCZ explosion carries its particle in the {@code ClientboundExplodePacket}, and the
 * client spawns it from {@code Explosion#finalizeExplosion}:
 *
 * <pre>
 *   this.level.addParticle(particleoptions, this.x, this.y, this.z, 1.0, 0.0, 0.0);
 * </pre>
 *
 * <p>That overload passes {@code force = false}, and {@code ClientLevel} reads it as:
 *
 * <pre>
 *   if (!force && player.distanceToSqr(x, y, z) &gt; 1024.0) return;   // 32 blocks
 * </pre>
 *
 * <p><b>So the client itself throws the explosion particle away beyond thirty-two blocks.</b>
 * Reported as "the effect stops showing past about thirty blocks", which is the exact
 * number. Nothing on the sending side was wrong - the packet arrives; the client declines
 * to spawn it.
 *
 * <h2>Why a relay rather than a fix at the source</h2>
 *
 * <p>{@code finalizeExplosion} is vanilla; the force flag is not reachable from a mod. What
 * IS reachable is {@code ExplosionEvent.Start}, which TaCZ fires through
 * {@code EventHooks.onExplosionStart} before the explosion runs - so the blast is spawned
 * again from here, with the packet built by hand and the limiter off.
 *
 * <p>Only for players BEYOND the client's own cut-off: inside thirty-two blocks the normal
 * channel already works, and sending a second copy would draw the effect twice.
 */
@EventBusSubscriber(modid = com.myhd2.hd2weapons.HD2Weapons.MOD_ID)
public final class FarBlastRelay {

    /** The client's own cut-off, squared: {@code ClientLevel#doAddParticle}. */
    private static final double CLIENT_CUTOFF_SQR = 1024.0D;

    private FarBlastRelay() {
    }

    @SubscribeEvent
    public static void onExplosionStart(ExplosionEvent.Start event) {
        if (!HD2WeaponParticles.HD2_BLAST_ENABLED) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        // TaCZ's own explosion type. Filtering on it keeps this off TNT, creepers and
        // anything else, which have their own visuals and are not ours to redraw.
        if (!(event.getExplosion() instanceof com.tacz.guns.util.block.ProjectileExplosion)) {
            return;
        }
        Vec3 centre = event.getExplosion().center();
        float radius = event.getExplosion().radius();

        // Skip explosions this mod already handles.
        //
        // An explosive round that hits an ENTITY makes TaCZ explode it AND arms a BlastEntity
        // from ImpactExplosionHandler - and that blast emits its own effect, with the limiter
        // off. Relaying this one too would draw the same explosion twice at range.
        if (BlastEntity.hasRecentArm(level.dimension(), centre, level.getGameTime(), 9.0D)) {
            return;
        }

        // Emit the versioned  payload for TaCZ-only blasts that did not arm
        // a BlastEntity (all players, no 32-block cutoff, authoritative inner/outer radii).
        net.minecraft.resources.ResourceLocation id = null;
        net.minecraft.world.entity.Entity src = event.getExplosion().getDirectSourceEntity();
        net.minecraft.world.phys.Vec3 dir = new Vec3(0.0D, -1.0D, 0.0D);
        boolean flak = false;
        if (src instanceof com.tacz.guns.entity.EntityKineticBullet bullet) {
            id = bullet.getGunId();
            Vec3 dm = bullet.getDeltaMovement();
            if (dm.lengthSqr() > 1.0E-6D) dir = dm.normalize();
            var owner = bullet.getOwner();
            if (owner != null) {
                flak = com.myhd2.hd2weapons.ammo.AmmoModeState.get(owner.getUUID())
                        == com.myhd2.hd2weapons.ammo.AmmoMode.FLAK
                        && com.myhd2.hd2weapons.data.HD2WeaponRegistry.supportsAmmoModes(id);
            }
        }
        float outerR = radius;
        float innerR = radius * 0.5F;
        if (id != null) {
            var defOpt = com.myhd2.hd2weapons.data.HD2WeaponRegistry.get(id);
            if (defOpt.isPresent()) {
                var def = defOpt.get();
                if (def.impactExplosionRadius() > 0.0F) {
                    outerR = def.impactExplosionRadius();
                    innerR = def.effectiveInnerRadius();
                }
            }
        }
        BlastPreset preset = BlastPreset.forId(id, flak);
        byte flags = preset.defaultAirburst ? BlastVfxPayload.FLAG_AIRBURST : 0;
        var bp = net.minecraft.core.BlockPos.containing(centre.x, centre.y, centre.z);
        if (level.getFluidState(bp).is(net.minecraft.tags.FluidTags.WATER)) {
            flags |= BlastVfxPayload.FLAG_UNDERWATER;
        }
        int seed = (int) (level.getGameTime() * 31L + (src == null ? 0 : src.getId() * 17L));
        BlastVfxPayload.sendToLevel(level, BlastVfxPayload.nextEventId(),
                preset, centre, innerR, outerR, dir, new Vec3(0.0D, 1.0D, 0.0D), flags, seed);
    }

    /**
     * Suppress TaCZ's duplicate ProjectileExplosion damage/block impact whenever HD2Weapons
     * owns the weapon's explosion via BlastEntity (e.g. EAT-411 ships damage=400, radius=35
     * inside its read-only gunpack, which previously killed players far outside the HD2 blast).
     */
    @SubscribeEvent
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (!(event.getExplosion() instanceof com.tacz.guns.util.block.ProjectileExplosion explosion)) {
            return;
        }
        if (!(explosion.getDirectSourceEntity() instanceof com.tacz.guns.entity.EntityKineticBullet bullet)) {
            return;
        }
        var gunId = bullet.getGunId();
        if (gunId == null) {
            return;
        }
        var def = com.myhd2.hd2weapons.data.HD2WeaponRegistry.get(gunId).orElse(null);
        if (def != null && def.explodesOnImpact()) {
            event.getAffectedEntities().clear();
            event.getAffectedBlocks().clear();
        }
    }
}
