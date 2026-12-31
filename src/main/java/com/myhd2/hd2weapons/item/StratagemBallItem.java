package com.myhd2.hd2weapons.item;

import net.minecraft.world.item.Item;

/**
 * 战备球 —— 输入序列完成之后被塞进玩家主手的那一颗球。
 * <p>
 * <b>它自己不做事。</b> 丢出去、瞄准、以及"什么时候该还回去"全在别处：
 * <ul>
 *   <li>左键 / 长按右键 → {@code StratagemClientTick}（客户端采集意图）</li>
 *   <li>真正生成信标 → {@code StratagemService.throwBeacon}（服务端权威）</li>
 *   <li>给球 / 收球 → {@code StratagemPlayerState.issueBall / reclaimBall}</li>
 * </ul>
 * <p>
 * <b>为什么不在 {@code use()} 里丢。</b> 右键被"瞄准"占用了（长按显示落点预测），
 * 而左键在原版里根本不经过物品 —— 所以两边都得在客户端输入层拦。
 * 物品类保持空壳，是为了让"它是谁"和"它怎么被用"不纠缠在一起。
 * <p>
 * 需要它存在的原因是：**玩家手上真的得有一件东西**。没有实体物品，
 * "左键丢出去"就没有可拦的目标，玩家也看不出自己处在"可以投了"的状态。
 */
public class StratagemBallItem extends Item {

    public StratagemBallItem(Properties properties) {
        super(properties);
    }
}
