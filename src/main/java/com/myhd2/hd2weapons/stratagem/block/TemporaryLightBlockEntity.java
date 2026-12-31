package com.myhd2.hd2weapons.stratagem.block;

import com.myhd2.hd2weapons.registry.HD2WeaponBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * {@link TemporaryLightBlock} 的状态：**什么时候把自己删掉**。
 * <p>
 * <b>为什么需要一个方块实体（而不是一个内存里的表）。</b>
 * 战备的落点闪光与地火照明都需要"过一会儿把光源撤掉"。早先的实现把待撤位置记在
 * {@code StratagemFlash} 的一个静态 {@code List} 里，由每 tick 的代码去撤 ——
 * 那有个绕不开的问题：**这张表在内存里，进程一崩就没了**，世界里就会永久留下
 * 不可见的光源方块（实测反馈的担心：「万一出现什么情况发光方块会残留在那」）。
 * <p>
 * 换成方块实体之后，"什么时候删"跟着**区块存档**走：
 * <ul>
 *   <li>正常路径：方块实体每 tick 自己检查到期 → 到点 {@code removeBlock}；</li>
 *   <li><b>崩溃 / 强杀</b>：{@code removeAtTick} 已经写进区块 NBT，
 *       下次加载时方块实体照常 tick → 照样会把自己删掉；</li>
 *   <li>区块卸载：方块实体不 tick，但**存档里的时间还在**，
 *       重新加载时（世界时间只会前进）立刻到期 → 自己删掉。</li>
 * </ul>
 * 于是**不需要任何"启动清理"代码**，残留是结构上不可能发生的。
 * <p>
 * <b>存的是绝对世界 tick。</b> {@code Level.getGameTime()} 跨重启是单调的
 * （存在 level.dat 里），所以绝对 tick 可以直接比较，不用换算。
 */
public class TemporaryLightBlockEntity extends BlockEntity {

    /** NBT key。加 mod 前缀，避免和别的 mod 撞。 */
    private static final String KEY_REMOVE_AT = "Hd2RemoveAt";

    /**
     * 到这个**绝对世界 tick** 就删掉自己。
     * <p>
     * {@code Long.MIN_VALUE} = 从没排程过（例如存档被改坏、或方块被别的东西放下来）。
     * 这种情况下 {@link #tick} 会**立刻**把它删掉 —— 方向是刻意的：
     * 宁可少亮一会儿，也不要留一个永远不走的僵尸光源。
     */
    private long removeAtTick = Long.MIN_VALUE;

    public TemporaryLightBlockEntity(BlockPos pos, BlockState state) {
        super(HD2WeaponBlocks.TEMPORARY_LIGHT_BE.get(), pos, state);
    }

    /**
     * 登记（或**延长**）到期时间。
     * <p>
     * 只延不缩：同一个位置被多次点亮时（弹幕连发、爆炸闪光 + 地火叠加），
     * 更长的那个需求说了算。
     *
     * @param tick 绝对世界 tick
     */
    public void removeAt(long tick) {
        if (tick > removeAtTick) {
            removeAtTick = tick;
            setChanged();
        }
    }

    /** 每 tick 由 {@code BlockEntityTicker} 调；到点就删自己。 */
    public static void tick(Level level, BlockPos pos, BlockState state,
                            TemporaryLightBlockEntity light) {
        if (level.isClientSide) {
            return;
        }
        if (level.getGameTime() >= light.removeAtTick) {
            // removeBlock 会把方块实体一起丢掉（`false` = 不触发邻居更新）。
            level.removeBlock(pos, false);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putLong(KEY_REMOVE_AT, removeAtTick);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        // 没有这个键 → getLong 返回 0 → 世界时间必然 >= 0 → 下一次 tick 立刻删掉自己。
        // 这正是我们想要的兜底方向（见 removeAtTick 的注释）。
        removeAtTick = tag.contains(KEY_REMOVE_AT) ? tag.getLong(KEY_REMOVE_AT) : Long.MIN_VALUE;
    }
}
