package com.myhd2.hd2weapons.stratagem;

/**
 * 服务端权威的战备运行时阶段。
 * <p>
 * <b>为什么必须是枚举而不是几个 boolean。</b> 明确禁止 boolean 拼装状态。用
 * {@code inputting} + {@code ready} + {@code beaconActive} + {@code onCooldown} 四个布尔
 * 可以拼出 16 种组合，其中 11 种没有意义（"正在输入 + 已经在冷却 + 信标在天上"），
 * 而每一种都会在某个分支里被当成合法状态读一次。枚举把"合法状态"压缩成 7 个，
 * 任何非法组合根本表达不出来。
 * <p>
 * 迁移图（唯一合法路径）：
 * <pre>
 *   IDLE ──begin──▶ INPUTTING ──sequence ok──▶ READY_TO_THROW
 *     ▲                 │                            │
 *     │                 │ cancel / 输错               │ throw
 *     │                 ▼                            ▼
 *     └────────────── IDLE ◀──cancel──── BEACON_ACTIVE
 *                                                  │ 信标落地
 *                                                  ▼
 *                                             CALLING_IN
 *                                                  │ 延迟到点
 *                                                  ▼
 *                                              EXECUTING
 *                                                  │ 载荷结算完成
 *                                                  ▼
 *                                              COOLDOWN ──到期──▶ IDLE
 * </pre>
 * <p>
 * {@link #EXECUTING} 是一个**瞬时**状态：载荷在同一个 tick 内结算完就进 COOLDOWN。
 * 它存在的意义是让"正在执行"这件事在日志与 {@code /hd2stratagem status} 里可见，
 * 并且让 {@link StratagemService} 的单次执行守卫有一个明确的状态可以卡。
 */
public enum StratagemPhase {

    /** 没有任何战备活动。 */
    IDLE,
    /** 正在输入方向序列。 */
    INPUTTING,
    /** 序列输入完成，等待投出信标。 */
    READY_TO_THROW,
    /** 信标在空中，尚未落地。 */
    BEACON_ACTIVE,
    /** 信标已落地，call-in 倒计时中。 */
    CALLING_IN,
    /** 载荷正在结算（同一 tick 内的瞬时状态）。 */
    EXECUTING,
    /** 已结算，冷却中。 */
    COOLDOWN;

    /**
     * 是否处于"一个 call 正在进行中"的阶段。
     * <p>
     * 用来判断"现在能不能开新的一次呼叫"，而不是在每个调用点各写一遍 {@code phase == X || phase == Y}。
     */
    public boolean hasActiveCall() {
        return this == BEACON_ACTIVE || this == CALLING_IN || this == EXECUTING;
    }

    /**
     * 是否处于"玩家可以主动取消"的阶段。
     * <p>
     * 载荷一旦结算完（{@link #COOLDOWN}）就不能再取消 —— 伤害已经落地了。
     */
    public boolean cancellable() {
        return this == INPUTTING || this == READY_TO_THROW || hasActiveCall();
    }
}
