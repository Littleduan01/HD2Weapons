package com.myhd2.hd2weapons.client;

import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/** Covers toggle ADS, held triggers and in-progress actions that began before opening. */
@OnlyIn(Dist.CLIENT)
public final class WristGunUse {
    private WristGunUse(){}
    public static boolean busy(LocalPlayer p){
        if(!(p.getMainHandItem().getItem() instanceof IGun))return false;
        var local=IClientPlayerGunOperator.fromLocalPlayer(p);
        var syn=IGunOperator.fromLivingEntity(p);
        return local.isAim() || local.isCharging() || local.getDataHolder().clientStateLock
                || syn.getSynIsAiming() || syn.getSynIsBolting() || syn.getSynReloadState().getStateType().isReloading()
                || syn.getSynDrawCoolDown()>0 || syn.getSynShootCoolDown()>0 || syn.getSynMeleeCoolDown()>0;
    }
}
