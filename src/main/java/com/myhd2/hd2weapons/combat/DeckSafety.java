package com.myhd2.hd2weapons.combat;

import com.tacz.guns.api.event.common.GunShootEvent;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

/** Wall and belt equipment are rendered without inventory stacks. Also lock pre-existing items aboard. */
@EventBusSubscriber(modid="hd2weapons")
public final class DeckSafety {
    private DeckSafety() {}
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void aboard(GunShootEvent event) {
        if(event.getShooter() instanceof Player p &&
                p.level().dimension().location().getPath().startsWith("hd2deck_r31_")) event.setCanceled(true);
    }
}
