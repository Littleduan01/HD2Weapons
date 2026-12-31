package com.myhd2.hd2weapons.mixin;

import com.myhd2.hd2weapons.combat.PlayerCombatModifiers;
import com.tacz.guns.client.gameplay.LocalPlayerAim;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Slows ADS progression proportionally when arms are broken (ergonomics penalty).
 * Runs client-side only.
 */
@Mixin(value = LocalPlayerAim.class, remap = false)
public abstract class LocalPlayerAimErgonomicsMixin {
    @Inject(method = "getAlphaProgress", at = @At("RETURN"), cancellable = true, remap = false)
    private void hd2weapons$scaleAimProgress(GunData gunData, CallbackInfoReturnable<Float> cir) {
        float factor = PlayerCombatModifiers.localErgonomicsFactor();
        if (factor == 1.0F) return;
        float progress = cir.getReturnValueF();
        if (progress > 0.0F) {
            cir.setReturnValue(progress * factor);
        }
    }
}
