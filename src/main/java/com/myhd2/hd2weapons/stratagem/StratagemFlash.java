package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.registry.HD2WeaponBlocks;
import com.myhd2.hd2weapons.stratagem.block.TemporaryLightBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * 打击落点的**闪光照明**。
 * <p>
 * 实测反馈：「爆炸点应该很亮」。粒子是画在屏幕上的，不照亮任何东西 ——
 * 要真的把周围地形照亮，就得在那一格放一个**光源方块**。
 * <p>
 * <b>用的是自己的 {@code hd2weapons:temporary_light}，不是原版 {@code Blocks.LIGHT}。</b>
 * 两者的差别只有一个，但很关键：<b>"什么时候撤掉"记在哪</b>。
 * 原版 {@code Blocks.LIGHT} 只能配一张内存里的待撤表 + 每 tick 的清理代码 ——
 * 进程一崩那张表就没了，世界里永久留下不可见的光源方块
 * （实测反馈的担心：「万一出现什么情况发光方块会残留在那」）。
 * {@code temporary_light} 把到期 tick 写进**方块实体的 NBT**（跟区块存档走），
 * 由方块实体自己到点删自己 —— <b>崩溃重启后照样会删</b>，而且
 * <b>这里一行清理代码都不需要</b>。
 * <p>
 * 所以这个类现在只剩"摆一簇光源"这一件事：布局、去重、延长寿命。
 * 没有待撤表，没有 {@code tick}，没有 {@code clearAll}。
 * <p>
 * <b>代价是它真的会短暂改世界。</b> 所以：
 * <ul>
 *   <li>只在**空气或可替换方块**上放，绝不覆盖实体方块；</li>
 *   <li>方块自带到期时间，到点自删；</li>
 *   <li>隐形但**挖得掉**（{@code strength(0)}），留一条人工兜底。</li>
 * </ul>
 */
public final class StratagemFlash {

    /** 闪光持续多少 tick。1 秒 —— 够看清"那儿炸了"，又不至于一直亮着。 */
    public static final int FLASH_TICKS = 20;

    /**
     * 光源之间的间隔（格）。
     * <p>
     * <b>为什么要一簇而不是一个。</b> 一个满亮光源的"很亮"区域其实只有它周围两三格 ——
     * 再往外就迅速衰减成普通亮度了。实测反馈"亮的范围还要再大些"就是这个原因：
     * 单点光源照不出一片亮。
     * <p>
     * 现在按 3×3 的网格摆一圈（间隔 {@code FLASH_SPREAD} 格）再加中心上下各一个，
     * 共 11 个光源。相邻光源间隔 4 格时，两者中间那格的光照仍然是 15−2 = 13，
     * 所以**中间不会出现暗斑**，而整体亮区从"一个点"扩到约 10 格见方。
     * <p>
     * 调大它就调大亮区。代价是每发一次打击多几次方块更新（一次性，不是每 tick）。
     */
    private static final int FLASH_SPREAD = 4;

    private StratagemFlash() {
    }

    /**
     * 在落点放一簇满亮光源（默认 {@link #FLASH_TICKS}）。
     *
     * @return 真的放下了几个
     */
    public static int flash(ServerLevel level, Vec3 at) {
        return flash(level, at, FLASH_TICKS);
    }

    /**
     * 同一簇光源，但**亮多久由调用方定**。
     * <p>
     * 凝固汽油弹要用它：地上烧多久，那一片就该亮多久。
     *
     * @param durationTicks 亮多少 tick
     * @return 真的放下了几个
     */
    public static int flash(ServerLevel level, Vec3 at, int durationTicks) {
        BlockPos center = BlockPos.containing(at);
        int placed = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                placed += place(level, center.offset(dx * FLASH_SPREAD, 0, dz * FLASH_SPREAD),
                        durationTicks);
            }
        }
        // 竖直方向也拉开一点，免得只有贴地那一层亮。
        placed += place(level, center.above(FLASH_SPREAD), durationTicks);
        placed += place(level, center.below(FLASH_SPREAD), durationTicks);
        return placed;
    }

    /**
     * 放一个光源方块；那一格已经是我们的光源时**延长它的寿命**。
     * <p>
     * ⚠️ <b>"延长"而不是"跳过"。</b> 炮弹落地时先放 1 秒的爆炸闪光，紧接着在**同一个位置**
     * 点地火（10 秒）—— 如果这里遇到已有光源就 {@code return 0}，
     * 火那一次的光永远放不进去，1 秒后地就黑了而地上还在烧。
     * 实测反馈：「火焰没亮光」。
     * <p>
     * 延长用 {@code removeAt}（**只延不缩**）：更长的那个需求说了算。
     *
     * @return 放下了返回 1，否则 0
     */
    private static int place(ServerLevel level, BlockPos pos, int durationTicks) {
        long removeAt = level.getGameTime() + Math.max(1, durationTicks);
        BlockState current = level.getBlockState(pos);
        if (current.is(HD2WeaponBlocks.TEMPORARY_LIGHT.get())) {
            if (level.getBlockEntity(pos) instanceof TemporaryLightBlockEntity light) {
                light.removeAt(removeAt);
            }
            return 0;
        }
        // 不覆盖实体方块 —— 打击点落在一块石头里的时候，把那块石头换成光源方块
        // 是"为了照明改了地形"，不是我们想要的。
        if (!current.isAir() && !current.canBeReplaced()) {
            return 0;
        }
        level.setBlock(pos, HD2WeaponBlocks.TEMPORARY_LIGHT.get().defaultBlockState(), 3);
        // setBlock 之后方块实体已经建好了。拿不到就说明注册出了问题 ——
        // 那种情况下这个光源永远不会自己删，所以**记一条警告**，别让它静默。
        if (level.getBlockEntity(pos) instanceof TemporaryLightBlockEntity light) {
            light.removeAt(removeAt);
        } else {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] temporary light at {} has no block entity - it will never "
                            + "remove itself. Check that the block entity type is registered.",
                    pos);
        }
        return 1;
    }
}
