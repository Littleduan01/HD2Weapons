package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.event.server.AmmoHitBlockEvent;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/**
 * Server-side hit emitter for dedicated blue plasma & golden-yellow laser weapon VFX.
 * Runs in event handlers only (never touches {@code EntityKineticBullet} during mod construction).
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class EnergyWeaponVfxHandler {

    private EnergyWeaponVfxHandler() {
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onGunHurtPre(EntityHurtByGunEvent.Pre event) {
        ResourceLocation gunId = event.getGunId();
        EnergyWeaponKind kind = EnergyWeaponKind.forId(gunId);
        if (kind == null) return;
        Entity victim = event.getHurtEntity();
        if (victim == null || !(victim.level() instanceof ServerLevel level)) return;

        Vec3 hit = ImpactExplosionHandler.impactPoint(event);
        if (hit == null) {
            hit = victim.getBoundingBox().getCenter();
        }
        Entity attacker = event.getAttacker();
        Entity bullet = event.getBullet();
        Vec3 start = computeStartPos(attacker, bullet, hit);
        Vec3 toStart = start.subtract(hit);
        Vec3 normal = toStart.lengthSqr() > 1.0E-6D ? toStart.normalize() : new Vec3(0.0D, 1.0D, 0.0D);
        int shooterId = attacker != null ? attacker.getId() : -1;
        int seed = (int) (level.getGameTime() * 37L + victim.getId() * 19L + (bullet != null ? bullet.getId() * 13L : 0L));
        EnergyWeaponVfxPayload.sendToLevel(level, kind, shooterId, start, hit, normal,
                EnergyWeaponVfxPayload.FLAG_ENTITY_HIT, seed);
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onAmmoHitBlock(AmmoHitBlockEvent event) {
        EntityKineticBullet ammo = event.getAmmo();
        if (ammo == null || !(ammo.level() instanceof ServerLevel level)) return;
        EnergyWeaponKind kind = EnergyWeaponKind.forId(ammo.getGunId());
        if (kind == null) return;

        var hitRes = event.getHitResult();
        Vec3 hit = hitRes.getLocation();
        var face = hitRes.getDirection();
        Vec3 normal = face != null
                ? new Vec3(face.getStepX(), face.getStepY(), face.getStepZ())
                : new Vec3(0.0D, 1.0D, 0.0D);
        Entity owner = ammo.getOwner();
        Vec3 start = computeStartPos(owner, ammo, hit);
        int shooterId = owner != null ? owner.getId() : -1;
        int seed = (int) (level.getGameTime() * 41L + ammo.getId() * 29L);
        EnergyWeaponVfxPayload.sendToLevel(level, kind, shooterId, start, hit, normal,
                EnergyWeaponVfxPayload.FLAG_BLOCK_HIT, seed);
    }

    private static Vec3 computeStartPos(Entity shooter, Entity bullet, Vec3 hit) {
        if (shooter != null && shooter.isAlive()) {
            Vec3 eye = shooter.getEyePosition();
            Vec3 look = shooter.getLookAngle();
            Vec3 flatRight = look.cross(new Vec3(0.0D, 1.0D, 0.0D));
            Vec3 right = flatRight.lengthSqr() > 1.0E-5D ? flatRight.normalize() : new Vec3(1.0D, 0.0D, 0.0D);
            return eye.add(look.scale(0.65D)).add(right.scale(0.24D)).add(0.0D, -0.14D, 0.0D);
        }
        if (bullet != null) {
            Vec3 vel = bullet.getDeltaMovement();
            if (vel.lengthSqr() > 1.0E-6D) {
                return hit.subtract(vel.normalize().scale(12.0D));
            }
            return bullet.position();
        }
        return hit.add(0.0D, 1.0D, 0.0D);
    }
}
