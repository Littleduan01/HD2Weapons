package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.event.server.AmmoHitBlockEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/** Server-authored cover stops a round even when TaCZ already collected later piercing hits. */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class ProjectileCoverHandler {
    public static final String COVER_TAG = "hd2weapons_projectile_cover";
    private static final String STOPPED = "hd2weapons:stopped_by_cover";

    private ProjectileCoverHandler() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onGunHit(EntityHurtByGunEvent.Pre event) {
        Entity bullet = event.getBullet();
        Entity target = event.getHurtEntity();
        if (bullet == null || !(bullet.level() instanceof ServerLevel)) return;
        if (bullet.getPersistentData().getBoolean(STOPPED)) {
            event.setCanceled(true);
            return;
        }
        if (target != null && target.getTags().contains(COVER_TAG)) {
            bullet.getPersistentData().putBoolean(STOPPED, true);
            event.setCanceled(true);
            bullet.discard();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onBlockHit(AmmoHitBlockEvent event) {
        Entity bullet = event.getAmmo();
        if (bullet != null && bullet.getPersistentData().getBoolean(STOPPED)) event.setCanceled(true);
    }
}
