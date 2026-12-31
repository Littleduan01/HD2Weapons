package com.myhd2.hd2weapons.data;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.builder.GunItemBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Resolve only installed pack entries. Keep the TaCZ API on the weapons side of the mod boundary. */
public final class LoadoutItems {
    private LoadoutItems() {}

    /** Read an already synchronized inventory stack. Never obtain or mutate a player from this helper. */
    public static ResourceLocation gunId(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem() instanceof com.tacz.guns.api.item.IGun item
                ? item.getGunId(stack) : null;
    }

    public static boolean available(ResourceLocation id) {
        return TimelessAPI.getCommonGunIndex(id)
                .filter(index -> !index.getGunData().getFireModeSet().isEmpty()).isPresent();
    }

    /** Same initial state as the pack's creative inventory item. No additional stacks. */
    public static ItemStack create(ResourceLocation id) {
        return TimelessAPI.getCommonGunIndex(id).map(index -> {
            var data = index.getGunData();
            if (data.getFireModeSet().isEmpty()) return ItemStack.EMPTY;
            return GunItemBuilder.create().setId(id)
                    .setFireMode(data.getFireModeSet().get(0))
                    .setAmmoCount(data.getAmmoAmount()).setHeatData(data.hasHeatData())
                    .setAmmoInBarrel(true).build(null);
        }).orElse(ItemStack.EMPTY);
    }
}
