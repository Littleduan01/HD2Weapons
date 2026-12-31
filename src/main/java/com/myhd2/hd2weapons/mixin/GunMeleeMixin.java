package com.myhd2.hd2weapons.mixin;

import com.myhd2.hd2weapons.combat.GunMeleeDamageSource;
import com.myhd2.hd2weapons.combat.HD2ExternalTarget;
import com.tacz.guns.item.ModernKineticGunItem;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Only the confirmed TaCZ melee contact, after its wind-up, cone and line-of-sight checks. */
@Mixin(value = ModernKineticGunItem.class, remap = false)
abstract class GunMeleeMixin {
    @Redirect(method = "doPerLivingHurt", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"),
            require = 1, allow = 1)
    private static boolean hd2weapons$meleeHit(LivingEntity target, DamageSource source, float original) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return target.hurt(source, original);
        }
        // Keep the original player attack (including PvP and protection checks) on ordinary targets.
        DamageSource hit = target instanceof HD2ExternalTarget
                ? new GunMeleeDamageSource(source, player) : source;
        return target.hurt(hit, GunMeleeDamageSource.STANDARD);
    }
}
