package com.myhd2.hd2weapons.stratagem.block;

import com.mojang.serialization.MapCodec;
import com.myhd2.hd2weapons.registry.HD2WeaponBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * **自毁光源方块** —— 战备的落点闪光与地火照明用它。
 * <p>
 * <b>为什么不用原版 {@code Blocks.LIGHT}。</b> 实测反馈：「我感觉你那种发光方式不太稳妥，
 * 万一出现什么情况发光方块会残留在那」。原版 {@code Blocks.LIGHT} 的删除时机只能记在
 * **内存里**（一个待撤表 + 每 tick 的清理代码），进程一崩就丢 —— 世界里留下不可见的光源方块。
 * <p>
 * 这个方块把"什么时候删"交给<b>它自己</b>：
 * <ol>
 *   <li>放置时 {@link TemporaryLightBlockEntity#removeAt} 写下一个绝对 tick；</li>
 *   <li>方块实体每 tick 检查 → 到点 {@code removeBlock}；</li>
 *   <li>那个 tick <b>存在区块存档里</b> → 崩溃重启后照样会删。</li>
 * </ol>
 * 于是**不需要任何清理代码**，残留结构上不可能发生。
 * <p>
 * <b>它是隐形的</b>（{@link BaseEntityBlock#getRenderShape} 返回 {@code INVISIBLE}），
 * 但**可以被挖掉**（{@code strength(0)} = 瞬间破坏）—— 留一条人工兜底：
 * 万一真出了什么我们没想到的情况，玩家一拳头就能把它清掉，不用改存档。
 * <p>
 * <b>它是可替换的</b>（{@code replaceable()}），所以往那一格放方块会正常覆盖它
 * —— 这也是"误放在自己家里"时的自然退路。
 */
public class TemporaryLightBlock extends BaseEntityBlock {

    /** 光照等级。15 = 满亮（火把是 14）。 */
    public static final int LIGHT_LEVEL = 15;

    public TemporaryLightBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(TemporaryLightBlock::new);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TemporaryLightBlockEntity(pos, state);
    }

    /**
     * 只给服务端 tick。
     * <p>
     * 客户端不需要知道"什么时候删" —— 方块被删掉时服务端会照常下发方块更新，
     * 客户端跟着删就行。少一条每 tick 的客户端路径。
     */
    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        return level.isClientSide ? null
                : createTickerHelper(type, HD2WeaponBlocks.TEMPORARY_LIGHT_BE.get(),
                        TemporaryLightBlockEntity::tick);
    }
}
