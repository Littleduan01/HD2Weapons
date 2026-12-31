package com.myhd2.hd2weapons.mixin;

import com.myhd2.hd2weapons.combat.PlayerCombatModifiers;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.world.entity.Entity;
import org.joml.Vector2d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds dive inertia + floor speed multiplier to TaCZ projectiles fired during
 * LAUNCH, AIR, or SLIDE (after TaCZ applies base velocity and shooter delta).
 */
@Mixin(value = EntityKineticBullet.class, remap = false)
public abstract class EntityKineticBulletDiveMixin {
    @Inject(method = "shootFromRotation", at = @At("RETURN"), remap = false)
    private void hd2weapons$applyDiveBoost(Entity shooter, float pitch, float yaw,
                                           float roll, float speed, Vector2d spread,
                                           CallbackInfo ci) {
        PlayerCombatModifiers.applyDiveBulletBoost((Entity) (Object) this, shooter);
    }
}
