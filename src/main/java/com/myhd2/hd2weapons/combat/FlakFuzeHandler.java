package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.ammo.AmmoMode;
import com.myhd2.hd2weapons.ammo.AmmoModeState;
import com.myhd2.hd2weapons.registry.HD2WeaponEntities;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import java.util.List;

/**
 * Proximity fuse for AC7 FLAK rounds.
 * <p>
 * <b>Why the fuse is evaluated at firing time, not in flight.</b>
 * The obvious implementation is to watch the round and detonate it when a Terminid
 * comes within the fuse radius. That does not work here, and the log proved it:
 * an AC7 round travels ~20 blocks per tick (400 m/s), so it is spawned, travels and
 * impacts inside a SINGLE tick. Every {@code EntityTickEvent} for a round arrives with
 * {@code isRemoved() == true} - there is no "in flight" sample to test.
 * <p>
 * So the firing line is evaluated instead, from the shooter's eye along their look
 * vector, at the moment the trigger is pulled. That is the only instant at which the
 * trajectory is knowable.
 * <p>
 * <b>Version fragility.</b> {@code EntityKineticBullet} lives in {@code com.tacz.guns.entity},
 * not the public {@code api} package; a TaCZ update may rename or move it. The
 * {@code instanceof} check simply stops matching if that happens, so the diagnostic goes
 * quiet rather than throwing.
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class FlakFuzeHandler {

    /** Terminids within this distance of the firing line trigger the fuse. */
    private static final double FUSE_RADIUS = 3.0D;

    /**
     * How far down the firing line the fuse looks.
     * <p>
     * Bounded rather than infinite: the corridor test inflates an AABB spanning the whole
     * range, and an unbounded one would scan the entire level every shot.
     */
    private static final double MAX_FUSE_RANGE = 96.0D;

    /** Fragments thrown by one burst. */
    private static final int SHRAPNEL_COUNT = 30;

    /** Radius of the detonation itself. */
    private static final float EXPLOSION_RADIUS = 2.5F;

    /**
     * Blast damage of one FLAK burst.
     * <p>
     * HD2's AC-8 flak airburst is 150 explosion damage; the 30 fragments are the rest of
     * its payload. Kept as a constant here rather than read from the weapon JSON because
     * this is the FLAK airburst, not the round's impact explosion - the two are separate
     * behaviours and the AC-7's {@code impactExplosionDamage} describes the latter.
     */
    private static final float FLAK_EXPLOSION_DAMAGE = 150.0F;

    /** Namespace whose entities the fuse reacts to. */
    private static final String TERMINID_NAMESPACE = "hd2enemies";

    /**
     * Safety fuse: the round will not detonate closer than this to the shooter.
     * <p>
     * Without it, a Terminid 4 blocks away would burst 1 block from the muzzle and the
     * explosion plus 30 fragments would hit the shooter - which is the opposite of what
     * a "safety fuse" is for. Inside this distance the round simply flies on and behaves
     * like a normal impact round.
     */
    private static final double MIN_SAFE_DISTANCE = 6.0D;

    /** Throttle for the shot trace. */
    private static final java.util.concurrent.atomic.AtomicLong DIAGNOSTIC_SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static final long DIAGNOSTIC_LIMIT = 12L;

    /** Throttle for the "fuse armed but the line was clear" trace. */
    private static final java.util.concurrent.atomic.AtomicLong NEAR_MISS_SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static final long NEAR_MISS_LIMIT = 8L;

    /**
     * Throttle for the projectile trace.
     * <p>
     * Kept from the earlier investigation: it is what established that rounds exist but
     * are already removed by the time the tick event fires. Still useful as a canary if
     * a future TaCZ version changes that behaviour.
     */
    private static final java.util.concurrent.atomic.AtomicLong PROJECTILE_SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static final long PROJECTILE_LIMIT = 10L;

    private FlakFuzeHandler() {
    }

    // ------------------------------------------------------------------ fuse

    /**
     * Fires the fuse from the shooting event.
     * <p>
     * Also logs the shot itself: "did the fuse do nothing" and "was a shot even fired"
     * are indistinguishable from the burst log alone.
     */
    @SubscribeEvent
    public static void onGunShoot(com.tacz.guns.api.event.common.GunShootEvent event) {
        if (!(event.getShooter() instanceof ServerPlayer shooter)) {
            return;
        }
        AmmoMode mode = AmmoModeState.get(shooter.getUUID());
        ResourceLocation gunId = gunIdOf(event.getGunItemStack());
        // The mode is per-player, so the gun has to opt in as well - otherwise every
        // weapon in the game inherits whatever mode the player last selected.
        boolean flak = mode == AmmoMode.FLAK
                && com.myhd2.hd2weapons.data.HD2WeaponRegistry.supportsAmmoModes(gunId);

        if (DIAGNOSTIC_SEEN.incrementAndGet() <= DIAGNOSTIC_LIMIT) {
            HD2Weapons.logger().info(
                    "[HD2Weapons] shot: {} gun={} side={} mode={} fuseArmed={}",
                    shooter.getName().getString(), gunId,
                    event.getLogicalSide(), mode, flak);
        }

        // The burst itself no longer happens here.
        //
        // It used to call evaluateFuse(level, shooter), which exploded at the nearest
        // Terminid to the firing line on the same tick the gun fired. The round never
        // travelled, so the fuse was invisible in practice and FLAK read as APHE with a
        // different label. The real fuse now runs inside EntityKineticBullet.tick()
        // (patched TaCZ), driven by EntityKineticBullet.proximityFuseRadius, which
        // HD2Weapons installs in its constructor.
        //
        // evaluateFuse() is left in place, unused, so the old behaviour can be restored by
        // one call if the TaCZ-side fuse ever has to be backed out.
        if (!flak) {
            return;
        }
        HD2Weapons.logger().debug(
                "[HD2Weapons] FLAK armed for {} - the fuse is on the round now", gunId);
    }

    /**
     * Spawns the fragment ring where the FLAK round actually burst.
     * <p>
     * <b>Why this is here and not on the shoot event.</b> The fragments used to be thrown by
     * {@code evaluateFuse()} at the moment the gun fired, which meant they appeared before the
     * round had travelled anywhere. Moving the fuse into TaCZ's bullet (so it detonates in
     * flight) left the fragments behind entirely - the burst happened but threw nothing, which
     * is what "the fragments are gone" was.
     * <p>
     * Hooking the hurt event instead puts them at the real burst point, and works for both
     * cases: a proximity burst and a plain direct hit both arrive here with the exact impact
     * position. Either way a FLAK round is a fragmenting round.
     */
    @SubscribeEvent
    public static void onGunHurt(com.tacz.guns.api.event.common.EntityHurtByGunEvent.Pre event) {
        if (event.getLogicalSide() != net.neoforged.fml.LogicalSide.SERVER) {
            return;
        }
        if (!(event.getAttacker() instanceof ServerPlayer shooter)) {
            return;
        }
        ResourceLocation gunId = event.getGunId();
        if (gunId == null
                || !com.myhd2.hd2weapons.data.HD2WeaponRegistry.supportsAmmoModes(gunId)) {
            return;
        }
        if (AmmoModeState.get(shooter.getUUID()) != AmmoMode.FLAK) {
            return;
        }
        if (!(shooter.level() instanceof ServerLevel level)) {
            return;
        }
        Vec3 at = event.getHitLocation();
        if (at == null && event.getHurtEntity() != null) {
            at = event.getHurtEntity().position()
                    .add(0.0D, event.getHurtEntity().getBbHeight() * 0.5D, 0.0D);
        }
        if (at == null) {
            return;
        }
        // Same safety rule as before: a burst this close would put the whole fragment ring in
        // the shooter's own face. Inside this distance the round simply behaves like an impact
        // round.
        if (at.distanceTo(shooter.getEyePosition()) < MIN_SAFE_DISTANCE) {
            return;
        }
        // The weapon travels with the fragments. A fragment is a separate entity with no tie
        // back to the round it came from, so without this a burst kill would show up on the
        // death message and nowhere else - the same hole explosions had.
        //
        // The gun id rather than the round: the round is discarded by the time this runs, and
        // the counter only needs to know which weapon did it.
        spawnShrapnel(level, at, shooter, KillCredit.of(gunId, event.getGunDisplayId()));
    }

    /**
     * Looks for a Terminid close to the firing line and bursts there.
     * <p>
     * Distance is measured from the target to the RAY, not to the shooter: a bug 3 blocks
     * to the side of a shot aimed 40 blocks away is still within the fuse radius of the
     * round's path and should set it off.
     */
    private static void evaluateFuse(ServerLevel level, ServerPlayer shooter,
                                     ResourceLocation gunId) {
        Vec3 eye = shooter.getEyePosition();
        Vec3 look = shooter.getLookAngle();
        Vec3 far = eye.add(look.scale(MAX_FUSE_RANGE));

        AABB corridor = new AABB(eye, far).inflate(FUSE_RADIUS);
        List<LivingEntity> candidates = level.getEntitiesOfClass(LivingEntity.class, corridor,
                FlakFuzeHandler::isTerminid);
        if (candidates.isEmpty()) {
            if (NEAR_MISS_SEEN.incrementAndGet() <= NEAR_MISS_LIMIT) {
                HD2Weapons.logger().info(
                        "[HD2Weapons] fuse armed, no Terminid within {} blocks of the "
                                + "firing line", FUSE_RADIUS);
            }
            return;
        }

        LivingEntity best = null;
        double bestAlong = Double.MAX_VALUE;
        for (LivingEntity target : candidates) {
            Vec3 centre = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
            Vec3 toTarget = centre.subtract(eye);
            double along = toTarget.dot(look);
            if (along < 0.0D || along > MAX_FUSE_RANGE) {
                continue; // behind the shooter, or beyond fuse range
            }
            double perpendicularSqr = toTarget.lengthSqr() - along * along;
            if (perpendicularSqr > FUSE_RADIUS * FUSE_RADIUS) {
                continue; // the round would pass wider than the fuse radius
            }
            if (along < bestAlong) {
                bestAlong = along;
                best = target;
            }
        }
        if (best == null) {
            return;
        }
        // Safety fuse: a target this close would put the burst (and its 30 fragments)
        // in the shooter's own face. Inside this distance the round flies on and behaves
        // like a normal impact round instead.
        if (bestAlong < MIN_SAFE_DISTANCE) {
            if (NEAR_MISS_SEEN.incrementAndGet() <= NEAR_MISS_LIMIT) {
                HD2Weapons.logger().info(
                        "[HD2Weapons] fuse held by safety distance (target at {} blocks, "
                                + "minimum {})",
                        String.format("%.1f", bestAlong), MIN_SAFE_DISTANCE);
            }
            return;
        }

        // Burst just short of the target so the fragments are thrown AT it rather than
        // spawned inside it.
        double burstDistance = Math.max(0.0D, bestAlong - FUSE_RADIUS);
        Vec3 burstPos = eye.add(look.scale(burstDistance));
        detonateAt(level, burstPos, shooter, best, gunId);
    }

    /**
     * Namespace test rather than a class check.
     * <p>
     * HD2Weapons must not depend on HD2Enemies (the dependency runs the other way), so
     * the entity is identified by where it comes from. It also means any future Terminid
     * is covered without touching this class.
     */
    private static boolean isTerminid(Entity entity) {
        if (!entity.isAlive() || entity.isRemoved()) {
            return false;
        }
        ResourceLocation id = EntityType.getKey(entity.getType());
        return id != null && TERMINID_NAMESPACE.equals(id.getNamespace());
    }

    // ------------------------------------------------------------------ burst

    private static void detonateAt(ServerLevel level, Vec3 pos, ServerPlayer shooter,
                                   LivingEntity target, ResourceLocation gunId) {
        // HD2 FLAK burst: 150 explosion damage. Delivered through BlastEntity rather than
        // Level#explode, because vanilla explosion damage is a function of the radius (a
        // 2.5-block blast does ~2.5 damage) and the HD2 figure is absolute. BlastEntity
        // also carries the blast centre as a damage-source position, which is what lets
        // the Terminid pipeline resolve WHICH body part the burst landed on.
        //
        // armCredited, not arm: this path has no round to derive a credit from, and the
        // burst's kills must still count for the gun that fired it.
        BlastEntity.armCredited(level, pos, FLAK_EXPLOSION_DAMAGE, EXPLOSION_RADIUS,
                BlastEntity.DEFAULT_PENETRATION, shooter, KillCredit.of(gunId, null));

        spawnShrapnel(level, pos, shooter, KillCredit.of(gunId, null));
        HD2Weapons.logger().info(
                "[HD2Weapons] FLAK burst by {} at ({}, {}, {}) - dmg={} + {} fragments, "
                        + "target {}",
                shooter.getName().getString(),
                String.format("%.1f", pos.x), String.format("%.1f", pos.y),
                String.format("%.1f", pos.z), FLAK_EXPLOSION_DAMAGE, SHRAPNEL_COUNT,
                target == null ? "-" : target.getType().toString());
    }

    /**
     * Throws fragments in a uniform sphere.
     * <p>
     * Uniform rather than clustered: theta uniform plus phi from acos of a uniform value
     * covers the sphere evenly. Taking phi uniformly would bunch fragments at the poles.
     */
    private static void spawnShrapnel(ServerLevel level, Vec3 origin, ServerPlayer shooter,
                                      KillCredit credit) {
        var random = level.getRandom();
        for (int i = 0; i < SHRAPNEL_COUNT; i++) {
            ShrapnelEntity fragment =
                    new ShrapnelEntity(HD2WeaponEntities.SHRAPNEL.get(), level);
            fragment.setOwner(shooter);
            fragment.setKillCredit(credit);

            double theta = random.nextDouble() * Math.PI * 2.0D;
            double cosPhi = 2.0D * random.nextDouble() - 1.0D;
            double sinPhi = Math.sqrt(Math.max(0.0D, 1.0D - cosPhi * cosPhi));
            double speed = 0.85D + random.nextDouble() * 0.9D;
            double dirX = sinPhi * Math.cos(theta);
            double dirY = cosPhi;
            double dirZ = sinPhi * Math.sin(theta);

            // Spawn slightly OUT along the fragment's own direction. The burst point can
            // be inside a Terminid, and fragments created exactly there start overlapping
            // it - every one would land a hit on tick 1 and the whole spray would vanish.
            double offset = 0.6D;
            fragment.setPos(origin.x + dirX * offset,
                    origin.y + dirY * offset,
                    origin.z + dirZ * offset);

            fragment.shoot(dirX, dirY, dirZ, (float) speed, 6.0F);
            level.addFreshEntity(fragment);
        }
    }

    // ------------------------------------------------------------------ diagnostics

    /**
     * Canary for the assumption behind this whole class: that TaCZ rounds are already
     * removed by the time the tick event fires. If a future TaCZ version keeps rounds
     * alive across ticks, this log will start showing {@code removed=false} and the
     * in-flight approach could be revisited.
     */
    @SubscribeEvent
    public static void onEntityTick(EntityTickEvent.Post event) {
        if (!(event.getEntity() instanceof EntityKineticBullet bullet)) {
            return;
        }
        if (PROJECTILE_SEEN.incrementAndGet() > PROJECTILE_LIMIT) {
            return;
        }
        HD2Weapons.logger().info(
                "[HD2Weapons] projectile: {} removed={} pos=({}, {}, {})",
                bullet.getClass().getName(), bullet.isRemoved(),
                String.format("%.1f", bullet.getX()),
                String.format("%.1f", bullet.getY()),
                String.format("%.1f", bullet.getZ()));
    }

    /** @return the TaCZ gun id, or null when the held item is not a gun */
    private static ResourceLocation gunIdOf(net.minecraft.world.item.ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        if (stack.getItem() instanceof com.tacz.guns.api.item.IGun gun) {
            return gun.getGunId(stack);
        }
        return null;
    }
}
