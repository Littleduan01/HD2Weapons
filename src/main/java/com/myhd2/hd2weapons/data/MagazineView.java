package com.myhd2.hd2weapons.data;

import com.tacz.guns.api.item.IGun;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.player.Player;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.util.AttachmentDataUtils;

/** Read-only projection for the field HUD. Never change the feed or ammunition stack. */
public final class MagazineView {
    private MagazineView() {}

    public record Readout(int loaded,int capacity,int reserve,int limit,String mode) {}

    /** Leave inventory-fed guns and heat gauges to their native renderer. */
    public static Readout read(Player player) {
        var stack=player.getMainHandItem();
        if (!(stack.getItem() instanceof IGun gun) || gun.useInventoryAmmo(stack)) return null;
        var index=TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).orElse(null);
        if(index==null)return null;
        var data=index.getGunData();
        var id=gun.getGunId(stack);
        int limit=data.getReloadData().getType()==com.tacz.guns.resource.pojo.data.gun.FeedType.MAGAZINE_ITEM
                ?SupplyItems.limit(id):0;
        if(data.hasHeatData() && (limit==0 || data.getAmmoAmount()==Integer.MAX_VALUE))return null;
        int chamber=gun.hasBulletInBarrel(stack) && data.getBolt()!=Bolt.OPEN_BOLT ? 1:0;
        int capacity=AttachmentDataUtils.getAmmoCountWithAttachment(stack,data);
        int reserve=0;
        if(data.getReloadData().isInfinite() || !IGunOperator.fromLivingEntity(player).needCheckAmmo())reserve=-1;
        else if(limit>0)reserve=SupplyItems.held(player.getInventory(),id);
        else if(gun.useDummyAmmo(stack))reserve=gun.getDummyAmmoAmount(stack);
        else {
            var inv=player.getInventory();
            for(int i=0;i<inv.getContainerSize();i++){
                var other=inv.getItem(i);
                if(other.getItem() instanceof IAmmo ammo && ammo.isAmmoOfGun(stack,other))reserve+=other.getCount();
                if(other.getItem() instanceof IAmmoBox box && box.isAmmoBoxOfGun(stack,other)){
                    if(box.isAllTypeCreative(other) || box.isCreative(other)){reserve=-1;break;}
                    reserve+=box.getAmmoCount(other);
                }
            }
        }
        return new Readout(rounds(stack)+chamber,capacity,reserve,limit,gun.getFireMode(stack).name());
    }
    public static int rounds(ItemStack item) {
        return !item.isEmpty() && item.getItem() instanceof IGun gun && !gun.useInventoryAmmo(item)
                ? gun.getCurrentAmmoCount(item) : -1;
    }
}
