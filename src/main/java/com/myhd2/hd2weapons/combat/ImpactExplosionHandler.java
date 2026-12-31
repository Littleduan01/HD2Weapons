package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.data.HD2WeaponDefinition;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/**
 * The second damage component of a shell that bursts where it lands.
 * <p>
 * In HD2 an AC-8 Autocannon round is <b>325 direct + 150 explosion</b>, and a CB-9
 * crossbow bolt is <b>270 + 350 explosion</b>. Before this class only the direct half
 * existed, so the AC-7 was strictly a rifle with a big number rather than the area
 * weapon it is in HD2 - and the "explosion penetration 4" the design owner asked for had
 * nothing to apply to.
 * <p>
 * The blast is handed to {@link BlastEntity}, which detonates on its next tick. That
 * one-tick gap is not incidental: {@code EntityHurtByGunEvent.Pre} fires <i>while</i>
 * TaCZ is still resolving the impact, and detonating there would re-enter the damage
 * pipeline for the very entity that is mid-damage. See {@code BlastEntity} for the rest.
 * <p>
 * <b>Interaction with FLAK.</b> This is independent of the proximity fuse. A FLAK round
 * bursts in the air before reaching the target, so it normally never gets here; when the
 * safety distance holds the fuse back, the round lands normally and does burst here,
 * which is the correct fallback.
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class ImpactExplosionHandler {

    /** Radius used when a weapon sets an explosion but no radius. */
    private static final float DEFAULT_RADIUS = 2.5F;

    private ImpactExplosionHandler() {
    }

    @SubscribeEvent
    public static void onGunHurtPre(EntityHurtByGunEvent.Pre event) {
        ResourceLocation gunId = event.getGunId();
        if (gunId == null) {
            return;
        }
        HD2WeaponDefinition def = HD2WeaponRegistry.get(gunId).orElse(null);
        if (def == null || !def.explodesOnImpact()) {
            return;
        }
        if (!(event.getHurtEntity().level() instanceof ServerLevel level)) {
            return;
        }

        Vec3 impact = impactPoint(event);
        if (impact == null) {
            return;
        }
        armBurst(level, gunId, def, impact, event.getAttacker(), event.getBullet(), null,
                "direct hit resolves first");
    }

    /**
     * The same burst, for a round that lands on <b>terrain</b>.
     * <p>
     * <b>Why this listener has to exist.</b> Until it did, an HD2 explosive round only burst
     * when it hit a CREATURE - {@link EntityHurtByGunEvent.Pre} is an entity event. A round
     * that landed on the ground produced no HD2 blast at all, and the only explosion the
     * player saw was TaCZ's own GunPack one (the EAT-411's is 400 damage over a
     * <b>35-block</b> radius). So "shoot next to a bug" - which is how a rocket is normally
     * used - dealt the GunPack's number and the HD2 figure never appeared at all. Reported as
     * "a non-direct hit still does not do 2000+", and it was never a distance problem: the
     * HD2 blast was simply never armed.
     * <p>
     * This fires before TaCZ's own block explosion (the event is posted at the top of
     * {@code onHitBlock}), so the HD2 blast and the GunPack blast still land on the same tick.
     */
    @SubscribeEvent
    public static void onAmmoHitBlock(
            com.tacz.guns.api.event.server.AmmoHitBlockEvent event) {
        com.tacz.guns.entity.EntityKineticBullet ammo = event.getAmmo();
        if (ammo == null || !(ammo.level() instanceof ServerLevel level)) {
            return;
        }
        ResourceLocation gunId = ammo.getGunId();
        if (gunId == null) {
            return;
        }
        HD2WeaponDefinition def = HD2WeaponRegistry.get(gunId).orElse(null);
        if (def == null || !def.explodesOnImpact()) {
            return;
        }
        var hit = event.getHitResult();
        var face = hit.getDirection();
        Vec3 wallNormal = face == null ? null : new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
        armBurst(level, gunId, def, hit.getLocation(), ammo.getOwner(), ammo, wallNormal,
                "terrain hit");
    }

    /**
     * Shared arm path, so an entity hit and a terrain hit cannot drift apart in how they read
     * the definition or apply the GunPack gate.
     */
    private static void armBurst(ServerLevel level, ResourceLocation gunId,
                                 HD2WeaponDefinition def, Vec3 impact, Entity attacker,
                                 Entity bullet, Vec3 wallNormal, String via) {
        // The blast's NUMBER comes from HD2, and so does its DAMAGE radius.
        //
        // Deliberately NOT the GunPack radius. The two radii are doing different jobs:
        // TaCZ's (the EAT-411's is 35 blocks) is the VISUAL scale, and it stays - the blast
        // effects are drawn from it and it is what the weapon was tuned to look like. Ours is
        // the radius damage actually reaches, and 35 blocks of 2500 damage would make the
        // EAT-411 a nuke that clears everything within 17 blocks. Keeping them separate is
        // what lets the explosion look huge and still only kill what it lands on.
        float damage = def.impactExplosionDamage();
        float radius = def.impactExplosionRadius() > 0.0F
                ? def.impactExplosionRadius() : DEFAULT_RADIUS;

        // Weapons whose GunPack script rewrites the blast must have their HD2 figures pushed
        // through that script, exactly as the script scales TaCZ's own values.
        //
        // Without this the GR-8's entire ammo system disappeared: its script sets
        // explosion_damage to 0/80/100/200 and explosion_radius to 3/4/6/8/24 depending on
        // which round is loaded, and a flat override replaced all of it with one number - so
        // switching rounds changed nothing. Same for the Plasma weapons' charge state.
        if (def.gunpackBlastGate() && attacker instanceof LivingEntity gateShooter) {
            // The script owns "does THIS mode explode at all", so ask it before arming.
            //
            // Match TaCZ's own EntityKineticBullet initialization by passing the gun's base
            // ExplosionData.isExplode() as the default:
            //   * ar21 ships explode=false and returns true only in BURST (grenade) mode.
            //   * gr8 ships explode=true and returns false only for ignite_extra.
            //   * gl21 / gp31 / rl77 ship explode=true and never handle explode_enabled.
            // Previously passing hardcoded 0.0F silenced gl21, gp31, rl77, and gr8 entirely
            // (and FarBlastRelay.onExplosionDetonate also cleared TaCZ's fallback blast).
            float defaultEnabled = defaultExplodeEnabled(gunId);
            float enabled = HD2WeaponRegistry.applyGunpackProperty(gateShooter, gunId,
                    "explode_enabled", defaultEnabled);
            if (enabled <= 0.0F) {
                return;
            }
        }
        if (def.gunpackScaling() && attacker instanceof LivingEntity shooter) {
            damage = HD2WeaponRegistry.applyGunpackProperty(shooter, gunId,
                    "explosion_damage", damage);
            radius = HD2WeaponRegistry.applyGunpackProperty(shooter, gunId,
                    "explosion_radius", radius);
        }

        // A script may say this round has no blast at all (the GR-8's shard round returns 0).
        // Arming a zero-damage blast would just be a wasted entity and a misleading log line.
        if (damage <= 0.0F) {
            HD2Weapons.logger().info(
                    "[HD2Weapons] impact burst suppressed for {} - the loaded round has no "
                            + "explosion (script returned 0)", def.label());
            return;
        }

        // 0005H sections 40-42: the blast's penetration is its OWN number, not the round's
        // direct-hit AP. Before this, every explosion in the game was BlastEntity's AP4
        // default, which made "explosive" and "armour-piercing" indistinguishable and meant
        // a Recoilless Rifle's warhead and its projectile could never disagree.
        //
        // A weapon that has not been given a real blast AP keeps the legacy AP4. It is NOT
        // defaulted to `def.penetration()`: inheriting a number measured for a completely
        // different interaction is worse than admitting the value is unknown, and section 42
        // names that shortcut specifically.
        int blastPen = def.explosionPenetration() > 0
                ? def.explosionPenetration() : BlastEntity.DEFAULT_PENETRATION;

        // 拆毁值走**同一条惯用法**（就是上面那两行），理由也一样：
        // HD2WeaponDefinition 只报"这把武器声明了什么"，0 = 未声明，回退由这里做。
        // 数值本身的唯一住处在 BlastEntity.DEFAULT_DEMOLITION_FORCE —— data 层不该为了
        // 一个默认值反过来依赖 combat 层（ 的方向是单向的）。
        //
        // ADR-008 §5.2：未声明的爆炸默认 30，也就是"当成榴弹"。失败方向是保守的那一边：
        // 未知武器**打不开外壳**（阈值 40），但仍然能进洞（20）——
        // 而不是被默认成能拆外壳的地堡炸弹。
        int demolition = def.demolitionForce() > 0
                ? def.demolitionForce() : BlastEntity.DEFAULT_DEMOLITION_FORCE;

        // The blast's SHAPE - full-damage radius as a fraction of the total - is HD2's
        // per-weapon number, and its SCALE can still have been rewritten by the GunPack script
        // just above (the GR-8's script picks 3 / 4 / 6 / 8 / 24 by loaded round). So carry the
        // RATIO through and apply it to whatever radius survived: a fixed inner radius would go
        // stale the moment a script changed the outer one, and would then be outside it.
        //
        // HD2's ratio is not 0.5 in general - across our 14 explosives it runs 0.167
        // (zeta:ultimatum, 2.0/12.0) to 0.767 (zeta:plas45, 2.3/3.0), and only 5 are 0.5.
        // 0.5 is kept only as the fallback for a weapon HD2 gives no inner radius for.
        float declaredOuter = def.impactExplosionRadius();
        float innerRatio = declaredOuter > 0.0F
                ? Math.min(1.0F, def.effectiveInnerRadius() / declaredOuter)
                : 0.5F;
        float inner = innerRatio * radius;

        BlastEntity armed = BlastEntity.arm(level, impact, damage, radius, inner, blastPen, demolition, attacker,
                bullet);
        if (wallNormal != null) {
            armed.withWallNormal(wallNormal);
        } else {
            armed.withEntityHit();
        }
        HD2Weapons.logger().info(
                "[HD2Weapons] impact burst armed: {} dmg={} r={} inner={} demo={} at ({}, {}, {}) ({})",
                def.label(), damage, radius, String.format("%.1f", inner), demolition,
                String.format("%.1f", impact.x), String.format("%.1f", impact.y),
                String.format("%.1f", impact.z), via);
    }

    private static float defaultExplodeEnabled(ResourceLocation gunId) {
        return com.tacz.guns.api.TimelessAPI.getCommonGunIndex(gunId)
                .map(index -> index.getGunData().getBulletData().getExplosionData())
                .map(data -> data != null && data.isExplode() ? 1.0F : 0.0F)
                .orElse(0.0F);
    }

    /**
     * Where the round actually landed.
     * <p>
     * {@code EntityHurtByGunEvent} carries no {@code TacHitResult}, and the bullet is
     * usually already far past the target (an AC-7 round covers ~20 blocks per tick), so
     * the bullet's own position is useless. Instead the last movement segment is clipped
     * against the victim's bounding box - the same technique the penetration handler
     * uses - and the entry point is taken.
     */
    /**
     * Where the round actually landed, derived from the bullet's last movement segment.
     * <p>
     * <b>Public because the impact spark in HD2Enemies needs exactly this.</b> The raw
     * {@code bullet.position()} is not usable: a TaCZ round covers ~20 blocks per tick, so
     * by the time the hurt event fires the bullet is usually well past the target - and on
     * some rounds the position it reports is nowhere near the victim at all. That is how the
     * white hit spark ended up appearing somewhere unrelated instead of at the point of
     * impact.
     * <p>
     * The technique: clip the last movement segment against the victim's bounding box and
     * take the entry point. Same derivation the penetration handler uses, kept in one place
     * so the spark and the blast can never disagree about where the hit was.
     */
    public static Vec3 impactPoint(EntityHurtByGunEvent event) {
        Entity victim = event.getHurtEntity();
        if (victim == null) {
            return null;
        }
        var box = victim.getBoundingBox().inflate(0.15D);
        Entity bullet = event.getBullet();
        if (bullet == null) {
            return box.getCenter();
        }
        Vec3 to = bullet.position();
        if (box.contains(to)) {
            return to;
        }
        Vec3 from = to.subtract(bullet.getDeltaMovement());
        return box.clip(from, to).orElseGet(() -> {
            Vec3 centre = box.getCenter();
            Vec3 toCentre = centre.subtract(to);
            if (toCentre.lengthSqr() < 1.0E-6D) {
                return centre;
            }
            return box.clip(to, to.add(toCentre.scale(2.0D))).orElse(centre);
        });
    }
}
