package com.myhd2.hd2weapons.mixin;

import com.tacz.guns.resource.pojo.data.gun.GunReloadData;
import com.tacz.guns.resource.pojo.data.gun.FeedType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=GunReloadData.class,remap=false)
public interface ReloadFeedAccessor {
    @Accessor("type") void hd2weapons$setType(FeedType type);
}
