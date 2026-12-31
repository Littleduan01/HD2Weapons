package com.myhd2.hd2weapons.client;

import com.tacz.guns.api.TimelessAPI;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/** Use the display selected by the equipped stack, including custom displays. */
@OnlyIn(Dist.CLIENT)
public final class HeldGunIcon {
    private HeldGunIcon() {}
    public static ResourceLocation texture(ItemStack stack){
        if(stack.isEmpty())return null;
        var display=TimelessAPI.getGunDisplay(stack).orElse(null);
        if(display==null)return null;
        var texture=display.getHUDTexture();
        return MissingTextureAtlasSprite.getLocation().equals(texture)?null:texture;
    }
}
