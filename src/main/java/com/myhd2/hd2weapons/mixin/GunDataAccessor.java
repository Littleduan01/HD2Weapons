package com.myhd2.hd2weapons.mixin;

import com.tacz.guns.resource.pojo.data.gun.GunData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = GunData.class, remap = false)
public interface GunDataAccessor {
    @Accessor("ergonomics")
    void hd2weapons$setErgonomics(float value);
}
