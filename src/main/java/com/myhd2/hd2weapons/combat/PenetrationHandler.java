package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.data.HD2WeaponDefinition;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/**
 * HD2 penetration POC.
 * <p>
 * Hooks the TaCZ <b>pre-damage</b> event so HD2 can decide the final damage without
 * touching TaCZ, the GunPack, or any mixin.
 * <p>
 * POC rule (task section 56):
 * <pre>
 *   PEN &gt; ARM  -&gt; 100%
 *   PEN == ARM -&gt;  50%
 *   PEN &lt;  ARM -&gt;   0%
 * </pre>
 * Runs only on the hit event. Nothing here is ticked.
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class PenetrationHandler {

    private PenetrationHandler() {
    }

    @SubscribeEvent
    public static void onGunHurtPre(EntityHurtByGunEvent.Pre event) {
        // Entities that own their own HD2 damage pipeline (Terminids) apply
        // penetration against their own armour model and body parts.
        // Stepping aside keeps the dependency one-way: HD2Enemies -> HD2Weapons.
        //
        // ⚠️ **The PART check is not redundant, it is the fix.**
        // A multipart Terminid makes its parent NOT pickable (`TerminidEntity.isPickable()`
        // returns `!isMultipartEntity()`, the vanilla contract the Ender Dragon follows), so
        // TaCZ's raycast lands on the `TerminidPartEntity` and `getHurtEntity()` is the PART,
        // not the creature. `TerminidPartEntity extends PartEntity<TerminidEntity>` and does
        // not itself implement {@link HD2ExternalTarget}, so the old single check did not
        // recognise it and this handler did NOT step aside. It then read the armour level of
        // an entity it has never heard of - `armorLevelOf` falls through to 0 - computed
        // `PEN > 0` -> 100%, and called `setBaseAmount(base)` at the bottom of this method.
        //
        // That call **overwrote the zero** `TerminidGunDamageHandler` had just written
        // (`event.setBaseAmount(0.0F)`, which exists precisely to stop TaCZ applying damage
        // itself), so TaCZ applied its own figure on top of the part damage. Measured in a
        // real session: 37.05 from the part pipeline + 67.5 from TaCZ = ~104.5 per round, and
        // the Bile Titan died to under one HMG magazine. The log gave it away - every
        // `[HD2Weapons] hit` line for a Terminid read `armor=0 part=N/A`, one per bullet, in
        // lockstep with the `[HD2Enemies] hit` lines.
        //
        // So: step aside for the creature AND for any part of one.
        if (event.getHurtEntity() instanceof HD2ExternalTarget
                || (event.getHurtEntity()
                        instanceof net.neoforged.neoforge.entity.PartEntity<?> part
                        && part.getParent() instanceof HD2ExternalTarget)) {
            return;
        }

        ResourceLocation gunId = event.getGunId();
        if (gunId == null) {
            return;
        }
        // 2026-12-19: every gun goes through the HD2 damage rules; unregistered guns use defaults.
        var registered = HD2WeaponRegistry.get(gunId);
        HD2WeaponDefinition def = registered
                .orElseGet(() -> HD2WeaponDefinition.defaults(gunId));

        java.util.UUID shooterId = event.getAttacker() == null ? null : event.getAttacker().getUUID();
        int penetration = registered.isPresent()
                ? HD2WeaponRegistry.effectivePenetration(gunId, shooterId)
                : def.penetration();
        int armor = armorLevelOf(event.getHurtEntity());
        float multiplier = penetrationMultiplier(penetration, armor);

        // Use BaseAmount, not Amount: Amount already includes the headshot multiplier,
        // so feeding it back would apply that bonus twice.
        // 2026-12-19: every target (not just Terminids) uses the HD2 standard damage number.
        // Guns without an HD2 figure fall back to TaCZ's own base amount.
        float hd2Standard = HD2WeaponRegistry.effectiveStandardDamage(gunId, shooterId);
        float base = hd2Standard > 0.0F ? hd2Standard : event.getBaseAmount();
        if (def.gunpackScaling() && hd2Standard > 0.0F
                && event.getAttacker() instanceof net.minecraft.world.entity.LivingEntity gunShooter) {
            base = HD2WeaponRegistry.applyGunpackDamageScaling(gunShooter, gunId, base);
        }
        event.setBaseAmount(base * multiplier);

        if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
            HD2Weapons.logger().info("[HD2Weapons] hit gun={} pen={} armor={} mult={} base {} -> {} final={} part={} hitPos={}",
                    gunId, penetration, armor, multiplier, base, event.getBaseAmount(),
                    event.getAmount(), partOf(event), hitPosOf(event));
        } else if (HD2Weapons.logger().isDebugEnabled()) {
            HD2Weapons.logger().debug("[HD2Weapons] hit gun={} pen={} armor={} mult={} base {} -> {} final={} part={} hitPos={}",
                    gunId, penetration, armor, multiplier, base, event.getBaseAmount(),
                    event.getAmount(), partOf(event), hitPosOf(event));
        }

        // Show the real numbers to the shooter - Minecraft has no damage numbers by default,
        // and the whole point of this POC is proving the damage actually differs.
        if (event.getAttacker() instanceof net.minecraft.server.level.ServerPlayer shooter) {
            shooter.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    String.format("§6[HD2] PEN %d vs ARM %d §7→§6 %.0f%% §7| dmg §c%.1f §7| %s",
                            penetration, armor, multiplier * 100f,
                            event.getAmount(), partOf(event))), true);
        }

        if (multiplier == 0.0f) {
            // Armor blocked it completely - do not cancel, just zero the damage so the
            // TaCZ damage source / hit feedback still fires consistently.
            event.getAttacker();
        }
    }

    /** Aligned with TerminidDamagePipeline.MATCHED_ARMOR_MULTIPLIER (AP==AV -> 65%). */
    public static float penetrationMultiplier(int penetration, int armor) {
        return switch (Integer.compare(penetration, armor)) {
            case 1 -> 1.0f;
            case 0 -> 0.65f;
            default -> 0.0f;
        };
    }

    /**
     * POC armor level: read from the entity's custom name, e.g. {@code ARMOR2}.
     * Real HD2Enemies will supply this from their own data later.
     */
    private static int armorLevelOf(Entity entity) {
        if (entity == null) {
            return 0;
        }
        Component name = entity.getCustomName();
        if (name == null) {
            return 0;
        }
        String raw = name.getString().toUpperCase().replace(" ", "");
        for (int i = 0; i < raw.length() - 5; i++) {
            if (raw.startsWith("ARMOR", i)) {
                char c = raw.charAt(i + 5);
                if (c >= '0' && c <= '9') {
                    return c - '0';
                }
            }
        }
        return 0;
    }

    /**
     * Best-effort hit position using only public API (option C before any mixin).
     * <p>
     * {@code EntityHurtByGunEvent} does NOT carry the {@code TacHitResult}, so we clip the
     * bullet's last movement segment against the target's bounding box. That is far more
     * accurate than {@code bullet.position()} (which is up to one tick of travel away at
     * 820 m/s), but it is still <b>APPROXIMATE</b> - never the exact TacHitResult location.
     */
    private static Vec3 approximateHitPos(Entity bullet, Entity target) {
        if (bullet == null || target == null) {
            return null;
        }
        Vec3 to = bullet.position();
        Vec3 from = to.subtract(bullet.getDeltaMovement());
        return target.getBoundingBox().clip(from, to).orElse(to);
    }

    private static String partOf(EntityHurtByGunEvent event) {
        Entity hurt = event.getHurtEntity();
        Entity bullet = event.getBullet();
        if (!(hurt instanceof LivingEntity living) || bullet == null) {
            return "N/A";
        }
        Vec3 hit = approximateHitPos(bullet, hurt);
        if (hit == null) {
            return "N/A";
        }
        double dy = hit.y - living.getY();
        if (dy > 1.35) {
            return "HEAD-like";
        }
        if (dy < 0.75) {
            return "LEG-like";
        }
        return "BODY-like";
    }

    private static String hitPosOf(EntityHurtByGunEvent event) {
        Entity bullet = event.getBullet();
        Entity hurt = event.getHurtEntity();
        if (bullet == null) {
            return "N/A";
        }
        Vec3 p = approximateHitPos(bullet, hurt);
        if (p == null) {
            return "N/A";
        }
        return String.format("(%.2f, %.2f, %.2f)", p.x, p.y, p.z);
    }
}
