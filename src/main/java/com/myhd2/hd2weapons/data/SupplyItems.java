package com.myhd2.hd2weapons.data;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.IMagazine;
import com.tacz.guns.item.MagazineItem;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.FeedType;
import com.tacz.guns.util.AttachmentDataUtils;
import net.minecraft.resources.ResourceLocation;
import com.tacz.guns.api.item.builder.AmmoItemBuilder;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;

/** Plan on detached inventory copies. Never add overflow entities or overwrite an equipment slot. */
public final class SupplyItems {
    private SupplyItems() {}
    /** Keep the first five hotbar slots for weapons, grenades and the temporary beacon. */
    public static final int FIRST_FREE = com.myhd2.hd2weapons.stratagem.StratagemRuntime.BALL_SLOT + 1;

    public record Change(int slot, ItemStack after) {}
    public record Plan(List<Change> changes, int units) {
        public void apply(Inventory inventory) {
            for (Change change : changes) inventory.setItem(change.slot(), change.after());
        }
    }

    public static int limit(ResourceLocation id){
        return MagazinePolicy.reserve(id.getNamespace(),id.getPath());
    }
    public static int held(Inventory inv,ResourceLocation id){
        int total=0;
        for(int i=0;i<inv.getContainerSize();i++){
            var stack=inv.getItem(i);
            if(stack.getItem() instanceof IMagazine mag && id.equals(mag.getMagazineGunId(stack)))
                total+=stack.getCount();
        }
        return total;
    }
    /** Refill loaded magazines (and chamber round on non-open-bolt guns) in equipment slots 0..2. */
    public static int refillLoadedMagazines(Inventory inventory) {
        int refilled = 0;
        for (int slot = 0; slot < 3 && slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (!(stack.getItem() instanceof IGun item)) continue;
            var id = item.getGunId(stack);
            if (id == null) continue;
            var index = TimelessAPI.getCommonGunIndex(id).orElse(null);
            if (index == null) continue;
            var data = index.getGunData();
            int maxAmmo = AttachmentDataUtils.getAmmoCountWithAttachment(stack, data);
            if (maxAmmo <= 0) maxAmmo = data.getAmmoAmount();
            boolean changed = false;
            if (maxAmmo > 0 && item.getCurrentAmmoCount(stack) < maxAmmo) {
                item.setCurrentAmmoCount(stack, maxAmmo);
                changed = true;
            }
            if (data.getBolt() != Bolt.OPEN_BOLT && data.getAmmoAmount() > 0 && !item.hasBulletInBarrel(stack)) {
                item.setBulletInBarrel(stack, true);
                changed = true;
            }
            if (changed) refilled++;
        }
        return refilled;
    }

    /** Restore reserve ammo using the standard supply allocation and top up loaded magazines on respawn. */
    public static int refillOnRespawn(Inventory inventory) {
        int refilled = refillLoadedMagazines(inventory);
        var plan = plan(inventory);
        plan.apply(inventory);
        int total = refilled + plan.units();
        if (total > 0) inventory.setChanged();
        return total;
    }

    /** Each box restores at most one starting allocation per approved weapon. */
    public static Plan plan(Inventory inventory) {
        return allocation(inventory, false);
    }

    /** Same slots and reserve ceilings as a squad box; halve the nominal grant before clamping. */
    public static Plan backpack(Inventory inventory) {
        return allocation(inventory, true);
    }

    static int portion(int units, boolean small) {
        return small && units > 0 ? Math.max(1, units / 2) : units;
    }

    private static Plan allocation(Inventory inventory, boolean small) {
        List<ItemStack> slots = new ArrayList<>(36);
        for (int i=0; i<36; i++) slots.add(inventory.getItem(i).copy());
        int units = 0;
        for (int slot=0; slot<2; slot++) {
            var stack = slots.get(slot);
            if (!(stack.getItem() instanceof IGun item)) continue;
            var id = item.getGunId(stack);
            var def = HD2WeaponRegistry.get(id).orElse(null);
            var expected = slot==0 ? HD2WeaponDefinition.WeaponSlot.PRIMARY : HD2WeaponDefinition.WeaponSlot.SECONDARY;
            if (def == null || def.weaponSlot() != expected) continue;
            var index = TimelessAPI.getCommonGunIndex(id).orElse(null);
            if (index == null) continue;
            var data = index.getGunData();
            if(data.getReloadData().isInfinite())continue;
            if(data.getReloadData().getType()==FeedType.MAGAZINE_ITEM){
                int limit=limit(id);
                int free=limit-held(inventory,id);
                if(free>0)units+=stage(slots,MagazineItem.create(id,1),portion(MagazinePolicy.start(limit),small),limit,free);
                continue;
            }
            var consumable = data.getAmmoId();
            if (consumable == null || data.getAmmoAmount() <= 0
                    || TimelessAPI.getCommonAmmoIndex(consumable).isEmpty()) continue;
            var example = AmmoItemBuilder.create().setId(consumable).setCount(1).build();
            int base = Math.min(data.getAmmoAmount(),64);
            units += stage(slots, example, portion(base, small), 2 * base, base);
        }
        var changes = new ArrayList<Change>();
        for (int i=FIRST_FREE; i<36; i++) {
            if (slots.get(i).getCount()!=inventory.getItem(i).getCount()) changes.add(new Change(i,slots.get(i)));
        }
        return new Plan(List.copyOf(changes),units);
    }

    /**
     * Restores a fraction (e.g. 0.30) of reserve capacity simultaneously for every
     * carried PRIMARY, SECONDARY, and SUPPORT weapon (rounded up, minimum 1 magazine/unit).
     */
    public static Plan planPercent(Inventory inventory, double fraction) {
        if (inventory == null || fraction <= 0.0D) return new Plan(List.of(), 0);
        List<ItemStack> slots = new ArrayList<>(36);
        for (int i = 0; i < 36; i++) slots.add(inventory.getItem(i).copy());
        var seen = new java.util.HashSet<ResourceLocation>();
        int units = 0;
        for (int slot = 0; slot < 36; slot++) {
            var stack = slots.get(slot);
            if (!(stack.getItem() instanceof IGun item)) continue;
            var id = item.getGunId(stack);
            if (id == null || !seen.add(id)) continue;
            var def = HD2WeaponRegistry.get(id).orElse(null);
            if (def == null) continue;
            var wslot = def.weaponSlot();
            if (wslot != HD2WeaponDefinition.WeaponSlot.PRIMARY
                    && wslot != HD2WeaponDefinition.WeaponSlot.SECONDARY
                    && wslot != HD2WeaponDefinition.WeaponSlot.SUPPORT) continue;
            var index = TimelessAPI.getCommonGunIndex(id).orElse(null);
            if (index == null) continue;
            var data = index.getGunData();
            if (data.getReloadData().isInfinite()) continue;
            if (data.getReloadData().getType() == FeedType.MAGAZINE_ITEM) {
                int limit = limit(id);
                if (limit <= 0) continue;
                int free = limit - held(inventory, id);
                if (free > 0) {
                    int add = Math.max(1, (int) Math.ceil(limit * fraction));
                    units += stage(slots, MagazineItem.create(id, 1), add, limit, free);
                }
                continue;
            }
            var consumable = data.getAmmoId();
            if (consumable == null || data.getAmmoAmount() <= 0
                    || TimelessAPI.getCommonAmmoIndex(consumable).isEmpty()) continue;
            var example = AmmoItemBuilder.create().setId(consumable).setCount(1).build();
            int base = Math.min(data.getAmmoAmount(), 64);
            int limit = 2 * base;
            int add = Math.max(1, (int) Math.ceil(limit * fraction));
            units += stage(slots, example, add, limit, limit);
        }
        var changes = new ArrayList<Change>();
        for (int i = FIRST_FREE; i < 36; i++) {
            if (slots.get(i).getCount() != inventory.getItem(i).getCount()) changes.add(new Change(i, slots.get(i)));
        }
        return new Plan(List.copyOf(changes), units);
    }

    static int stage(List<ItemStack> slots, ItemStack sample, int unit) {
        return stage(slots,sample,unit,2*unit,unit);
    }
    private static int stage(List<ItemStack> slots, ItemStack sample, int unit,int limit,int free) {
        if (sample.isEmpty() || unit<=0) return 0;
        int held=0;
        for (var s:slots) if (ItemStack.isSameItemSameComponents(s,sample)) held+=s.getCount();
        int quantity=Math.min(free,Math.min(unit,limit-held));
        if (quantity<=0) return 0;
        int need=quantity;
        // Existing partial stacks first. The weapon and grenade slots are never displaced.
        for(int pass=0; pass<2; pass++) {
            for(int i=FIRST_FREE; i<slots.size() && need>0; i++) {
                var s=slots.get(i);
                if (pass==0 ? !ItemStack.isSameItemSameComponents(s,sample) : !s.isEmpty()) continue;
                int add=Math.min(need, Math.min(64,sample.getMaxStackSize())-s.getCount());
                if(add<=0) continue;
                slots.set(i,sample.copyWithCount(s.getCount()+add));
                need-=add;
            }
        }
        return quantity-need;
    }
}
