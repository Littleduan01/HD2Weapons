package com.myhd2.hd2weapons.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.myhd2.hd2weapons.combat.PlayerCombatModifiers;
import com.tacz.guns.client.event.FirstPersonRenderGunEvent;
import com.tacz.guns.client.model.BedrockGunModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fixes the ADS ergonomics bypass in TaCZ:
 * <ol>
 *   <li>{@code applyErgonomicsLag} multiplied lag by {@code (1 - aimingProgress * 0.8f)},
 *       wiping out 80% of both visual barrel lag and bullet-direction lag the instant the
 *       player aimed down sights.</li>
 *   <li>{@code applyErgonomicsLag} ran before {@code applyAnimationConstraintTransform},
 *       which reads {@code rootNode.additionalQuaternion} and subtracts out remaining visual
 *       rotation during ADS on constrained sights.</li>
 * </ol>
 * Moving the call to the tail of {@code applyFirstPersonGunTransform} with {@code aimingProgress = 0}
 * keeps full ergonomics lag active in both hipfire and ADS (visual + server bullet lag),
 * and scales catch-up speed when arms are injured.
 */
@Mixin(value = FirstPersonRenderGunEvent.class, remap = false)
public abstract class ErgonomicsAdsLagMixin {

    @Shadow(remap = false)
    private static void applyErgonomicsLag(BedrockGunModel model, LocalPlayer player,
                                           ItemStack gunStack, float aimingProgress) {
        throw new AssertionError();
    }

    @Redirect(
            method = "applyGunMovements",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/tacz/guns/client/event/FirstPersonRenderGunEvent;applyErgonomicsLag(Lcom/tacz/guns/client/model/BedrockGunModel;Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/world/item/ItemStack;F)V"
            ),
            remap = false
    )
    private static void hd2weapons$deferErgonomicsLag(BedrockGunModel model, LocalPlayer player,
                                                      ItemStack gunStack, float aimingProgress) {
        // Deferred to applyFirstPersonGunTransform tail so ADS animation constraints never cancel it.
    }

    @Inject(method = "applyFirstPersonGunTransform", at = @At("TAIL"), remap = false)
    private static void hd2weapons$applyFullErgonomicsLag(LocalPlayer player, ItemStack gunItemStack,
                                                          PoseStack poseStack, BedrockGunModel model,
                                                          float partialTicks, CallbackInfo ci) {
        applyErgonomicsLag(model, player, gunItemStack, 0.0F);
    }

    @Inject(method = "getErgonomicsLagRate", at = @At("RETURN"), cancellable = true, remap = false)
    private static void hd2weapons$scaleLagRateForLimbs(ItemStack gunStack,
                                                        CallbackInfoReturnable<Float> cir) {
        float factor = PlayerCombatModifiers.localErgonomicsFactor();
        if (factor != 1.0F) {
            cir.setReturnValue(Math.max(0.5F, cir.getReturnValueF() * factor));
        }
    }
}
