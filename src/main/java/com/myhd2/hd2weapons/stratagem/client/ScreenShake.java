package com.myhd2.hd2weapons.stratagem.client;

import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

/**
 * 屏幕震动（爆炸反馈）。
 * <p>
 * <b>为什么不是"加个摄像机偏移"就完了。</b> 震屏最容易被做坏的地方是**叠加**：
 * 连续两次爆炸如果各加各的幅度，画面会抖成筛子而且停不下来。
 * 所以这里取"剩余幅度与新的取最大"，而不是相加 —— 连炸的观感是"抖得更狠一点"，
 * 不是"抖两倍久"。
 * <p>
 * <b>只在客户端。</b> 服务端发一条 {@code StratagemImpactPayload} 说"这儿炸了、力度多少"，
 * 剩下全在这里。改过的客户端最多让自己多抖两下，影响不到任何人。
 * <p>
 * <b>衰减是二次的。</b> 线性衰减收尾太突然，二次衰减（{@code (remaining/duration)²}）
 * 收得自然，像被冲击波晃了一下。
 */
public final class ScreenShake {

    /** Smooth reset window in client ticks. */
    private static final int DURATION = 8;

    /** Hard peak cap in degrees. */
    private static final float MAX_ANGLE = 0.9F;

    private static final boolean SHAKE_ENABLED =
            Boolean.parseBoolean(System.getProperty("hd2.vfxShake", "true"));

    private static int remaining;
    private static float amplitude;
    private static final RandomSource RANDOM = RandomSource.create();

    private ScreenShake() {
    }

    /**
     * 触发一次震动。
     *
     * @param power 0..1；服务端已经按距离衰减过
     */
    public static void trigger(float power) {
        if (!SHAKE_ENABLED) return;
        float wanted = Mth.clamp(power, 0.0F, 1.0F);
        float decayed = amplitude * (remaining / (float) DURATION);
        if (wanted >= decayed) {
            amplitude = wanted;
            remaining = DURATION;
            // 每次重新取种子，否则连续两次爆炸的抖动波形完全一样，看起来像卡带。
            RANDOM.setSeed(System.nanoTime());
        }
    }

    /** 每客户端 tick 调一次。 */
    public static void tick() {
        if (remaining > 0) {
            remaining--;
        }
    }

    public static boolean active() {
        return remaining > 0 && amplitude > 0.0F;
    }

    private static float envelope() {
        float t = remaining / (float) DURATION;
        return amplitude * MAX_ANGLE * t * t;
    }

    /** 偏航偏移（度）。 */
    public static float yawOffset() {
        return (float) Math.sin(RANDOM.nextDouble() * 6.283185307179586D) * envelope();
    }

    /** 俯仰偏移（度）。 */
    public static float pitchOffset() {
        return (float) Math.sin(RANDOM.nextDouble() * 6.283185307179586D) * envelope();
    }

    /** 翻滚偏移（度）。这是"晃了一下"最明显的那一维。 */
    public static float rollOffset() {
        return (float) Math.sin(RANDOM.nextDouble() * 6.283185307179586D) * envelope();
    }

    /** 换服务器 / 断线时清掉，别把上一个服务器的余震带过来。 */
    public static void reset() {
        remaining = 0;
        amplitude = 0.0F;
    }
}
