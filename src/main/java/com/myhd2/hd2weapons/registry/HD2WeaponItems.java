package com.myhd2.hd2weapons.registry;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.item.StratagemBallItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * HD2Weapons 自己的物品。
 * <p>
 * 目前只有一件：**战备球**。它在输入序列完成之后被服务端塞进玩家主手，
 * 左键丢出去、长按右键瞄准（见 {@link StratagemBallItem} 与
 * {@code StratagemClientTick}）。
 * <p>
 * 注册在这里而不是 HD2Enemies —— 依赖方向是 HD2Enemies → HD2Weapons，不能反过来。
 */
public final class HD2WeaponItems {

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(Registries.ITEM, HD2Weapons.MOD_ID);

    /**
     * 战备球。
     * <p>
     * {@code stacksTo(1)}：它是一个"当前这次呼叫的凭证"，不是可堆叠的消耗品。
     * 允许堆叠会让"手上那一颗是哪一次呼叫的"变得无法回答。
     * <p>
     * 模型用原版 {@code item/generated}（一张 16x16 的图）而不是那套三角网格 ——
     * 手持物的第一人称渲染走的是完全不同的路径（{@code ItemRenderer}），
     * 塞网格进去要重写一堆东西，而收益只是"手上的球更立体"。
     * 飞出去的那颗球用的是真网格（见 {@code StratagemBeaconRenderer}）。
     */
    public static final DeferredHolder<Item, StratagemBallItem> STRATAGEM_BALL =
            ITEMS.register("stratagem_ball", () -> new StratagemBallItem(new Item.Properties()
                    .stacksTo(1)
                    .fireResistant()));

    private HD2WeaponItems() {
    }

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        HD2Weapons.logger().info("[HD2Weapons] item registered: {}",
                ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem_ball"));
    }
}
