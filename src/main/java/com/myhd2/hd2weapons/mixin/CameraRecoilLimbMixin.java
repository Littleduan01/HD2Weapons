package com.myhd2.hd2weapons.mixin;

import com.myhd2.hd2weapons.combat.PlayerCombatModifiers;
import com.tacz.guns.client.event.CameraSetupEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Pose;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Scales both pitch and yaw camera recoil for broken arms and crouched stance.
 * Runs client-side only.
 */
@Mixin(value = CameraSetupEvent.class, remap = false)
public abstract class CameraRecoilLimbMixin {
    /** 30% recoil reduction while crouched (between standing 1.0 and TaCZ prone 0.5). */
    private static final double CROUCH_RECOIL_MULTIPLIER = 0.70D;

    @ModifyArg(
            method = "initialCameraRecoil",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/tacz/guns/api/modifier/ParameterizedCache;eval(D)D"
            ),
            index = 0,
            remap = false
    )
    private static double hd2weapons$scaleRecoilModifier(double original) {
        double scaled = original;
        float limbFactor = PlayerCombatModifiers.localRecoilFactor();
        if (limbFactor != 1.0F) {
            scaled *= limbFactor;
        }
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null && player.isCrouching() && !player.isSwimming()
                && player.getPose() == Pose.CROUCHING) {
            scaled *= CROUCH_RECOIL_MULTIPLIER;
        }
        return scaled;
    }
}
