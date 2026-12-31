package com.myhd2.hd2weapons.mixin;

import com.myhd2.hd2weapons.data.DefaultGunErgonomics;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.pojo.GunIndexPOJO;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = CommonGunIndex.class, remap = false)
abstract class CommonGunIndexMixin {
    // Both pack loading and client network deserialization build this index.
    // Mutate the shared GunData once per load, before attachment modifiers run.
    @Inject(method = "checkData", at = @At("RETURN"))
    private static void hd2weapons$applyHandling(GunIndexPOJO pojo, CommonGunIndex index, CallbackInfo ci) {
        ResourceLocation id = pojo.getData();
        var reload=index.getGunData().getReloadData();
        String path=id.getPath();
        if(id.getNamespace().equals("tacz") && path.endsWith("_data")
                && com.myhd2.hd2weapons.data.MagazinePolicy.standard(path.substring(0,path.length()-5))>0
                && reload.getType()==com.tacz.guns.resource.pojo.data.gun.FeedType.MAGAZINE && !reload.isInfinite()){
            ((ReloadFeedAccessor)(Object)reload).hd2weapons$setType(
                    com.tacz.guns.resource.pojo.data.gun.FeedType.MAGAZINE_ITEM);
        }
        int value = DefaultGunErgonomics.lookup(id.getNamespace(), id.getPath());
        if (value >= 0) {
            ((GunDataAccessor) (Object) index.getGunData()).hd2weapons$setErgonomics(value);
        }
    }
}
