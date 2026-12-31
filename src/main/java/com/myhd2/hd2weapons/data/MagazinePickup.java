package com.myhd2.hd2weapons.data;

import com.tacz.guns.api.item.IMagazine;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;

/** Never remove a stack from the ground, or override ownership, delay or another pickup veto. */
@EventBusSubscriber(modid="hd2weapons")
public final class MagazinePickup {
    private MagazinePickup(){}
    @SubscribeEvent public static void check(ItemEntityPickupEvent.Pre event){
        var player=event.getPlayer();
        var stack=event.getItemEntity().getItem();
        if(!(stack.getItem() instanceof IMagazine mag) || player.isCreative()
                || !player.level().dimension().location().getPath().startsWith("mission_"))return;
        var id=mag.getMagazineGunId(stack);
        int limit=SupplyItems.limit(id);
        if(limit>0 && SupplyItems.held(player.getInventory(),id)+stack.getCount()>limit)
            event.setCanPickup(TriState.FALSE);
    }
}
