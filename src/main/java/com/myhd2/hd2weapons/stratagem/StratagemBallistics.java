package com.myhd2.hd2weapons.stratagem;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 轨道炮弹的弹道解算。
 * <p>
 * <b>为什么飞行时间不能是常数。</b> 早先的版本把 {@code flightTicks} 直接设成定义里的
 * {@code callInTimeTicks}（HD2 的 4.45 秒），于是不管船在头顶还是三百格外，
 * 炮弹都"恰好"用 4.45 秒到达 —— 这意味着**远处的炮弹飞得比近处快**，
 * 而实测反馈正是："离远了炮弹就还是直接从天上垂直打下来了"（速度被反推得离谱），
 * 以及"预计抵达时间应该是实时的，比如你在驱逐舰下面时间就短一些"。
 * <p>
 * 现在改成**固定炮口初速**，飞行时间由距离解出来：
 * <pre>
 *   x(t) = x₀ + vₓ·t               水平匀速
 *   y(t) = y₀ + v_y·t − ½·g·t²     竖直受重力
 *   |v| = 常数（炮口初速）
 * </pre>
 * 令 {@code u = t²}，代入消元后得到关于 u 的一元二次方程：
 * <pre>
 *   ¼g²·u² + (Δy·g − v²)·u + (d² + Δy²) = 0
 * </pre>
 * 取**较小的那个正根**（飞行更短、俯冲更陡的那条弹道）。目标在炮口下方，
 * 所以对方程来说 Δy &lt; 0，小根总是存在。
 * <p>
 * 于是：船在头顶 → 约 1.7 秒；三百格外 → 约 5 秒。**同一个炮口初速，不同的到达时间。**
 */
public final class StratagemBallistics {

    /**
     * 弹道重力（格/tick²）。
     * <p>
     * 0.035 是调出来的：在 120 格落差下肉眼能看出弧线，又不至于像迫击炮。
     */
    public static final double GRAVITY = 0.035D;

    /**
     * 炮口初速（格/tick）= 60 m/s。
     * <p>
     * 取这个值是为了让"头顶"和"三百格外"落在 2~5 秒这个可玩的区间里。
     * 数值本身是设计取值，不是 HD2 数据 —— 标 POC。
     */
    public static final double MUZZLE_SPEED = 3.0D;

    /** 飞行时间上下限（tick）。下限保证"有延迟"这件事始终成立，上限防离谱值。 */
    public static final int MIN_FLIGHT_TICKS = 20;
    public static final int MAX_FLIGHT_TICKS = 400;

    private StratagemBallistics() {
    }

    /**
     * 这个目标需要多大的炮口初速。
     * <p>
     * 绝大多数情况下就是 {@link #MUZZLE_SPEED}。但目标特别远时（玩家带着信标跑出去
     * 一千多格），固定初速**根本打不到** —— 判别式会变成负数。
     * 这时候按"刚好够到"的下限把初速抬上去，而不是悄悄退化成一条直线：
     * <pre>
     *   需要  v² ≥ g·(Δy + √(d² + Δy²))
     * </pre>
     * 乘 1.05 是留一点余量，避免正好落在判别式为零的临界点上（那里数值不稳）。
     */
    public static double requiredSpeed(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double d = Math.sqrt(dx * dx + dz * dz);
        double needed = GRAVITY * (dy + Math.sqrt(d * d + dy * dy));
        return Math.max(MUZZLE_SPEED, Math.sqrt(Math.max(0.0D, needed)) * 1.05D);
    }

    /**
     * 解出飞行 tick 数。
     *
     * @param from     炮口位置
     * @param to       目标位置
     * @param minTicks 下限（通常传定义里的 {@code callInTimeTicks}，保留 HD2 的节奏感）
     * @return 飞行 tick 数，已 clamp 到 [{@link #MIN_FLIGHT_TICKS}, {@link #MAX_FLIGHT_TICKS}]
     *         并保证 ≥ {@code minTicks}
     */
    public static double solveFlightTicks(Vec3 from, Vec3 to, int minTicks) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double v = requiredSpeed(from, to);
        double g = GRAVITY;

        double a = 0.25D * g * g;
        double b = dy * g - v * v;
        double c = horizontal * horizontal + dy * dy;
        double discriminant = b * b - 4.0D * a * c;

        double ticks;
        if (discriminant <= 0.0D) {
            // 理论上到不了这里（requiredSpeed 已经保证有解）。真到了就用最短时间。
            ticks = MIN_FLIGHT_TICKS;
        } else {
            double root = Math.sqrt(discriminant);
            double u1 = (-b - root) / (2.0D * a);
            double u2 = (-b + root) / (2.0D * a);
            double u = u1 > 0.0D ? u1 : u2;
            ticks = u > 0.0D ? Math.sqrt(u) : MIN_FLIGHT_TICKS;
        }
        double lower = Math.max(MIN_FLIGHT_TICKS, minTicks);
        return Mth.clamp(ticks, lower, MAX_FLIGHT_TICKS);
    }

    /**
     * 给定飞行时间，算出炮口速度矢量（抛物线的出膛方向）。
     * <p>
     * {@code v_y = (Δy + ½gT²) / T} —— 从"T 之后正好落在目标高度"反解出来的。
     */
    public static Vec3 muzzleVelocity(Vec3 from, Vec3 to, double flightTicks) {
        double t = Math.max(1.0D, flightTicks);
        return new Vec3(
                (to.x - from.x) / t,
                (to.y - from.y + 0.5D * GRAVITY * t * t) / t,
                (to.z - from.z) / t);
    }
}
