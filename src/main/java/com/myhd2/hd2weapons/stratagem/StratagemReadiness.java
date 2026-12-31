package com.myhd2.hd2weapons.stratagem;

/**
 * 「现在能不能用」这条判据，以及由它推出的**显示阶段**。
 * <p>
 * <b>为什么单独一个类。</b> 这条判据已经错过两次，而且两次都不是"算错了"，
 * 是**读错了量**：
 * <ol>
 *   <li>第一次：客户端闸门读**原始** {@code phase}，而 HUD 读 {@code displayPhase()} ——
 *       玩家看得见"就绪"却按不动；</li>
 *   <li>第二次：{@code displayPhase()} 只认 <b>displayId 那一件</b>的倒计时，
 *       而 displayId 是"最后一个打完的呼叫"。三个战备冷却长度不同（80 s / 240 s）
 *       时，玩家等的是 80 s 那件，读数却在倒 240 s —— 面板一直写"冷却中"。</li>
 * </ol>
 * 两次的共同点是：**判据藏在客户端类里，而客户端类进不了离线自测子集**
 * （{@code StratagemClientState} 引用 {@code Minecraft}）。所以把判据挪到这里 ——
 * 纯 JDK、无任何 MC 依赖，于是 {@code tools/sim_stratagem.py} 能把它编译进子集并钉住。
 * <p>
 * <b>这个类不做权威判定。</b> 它只回答"客户端/显示层该认为能不能用"，
 * 真正的成败仍然由服务端 {@code StratagemService.begin} / {@code direction} 决定，
 * 客户端算错了只会早一帧显示"就绪"，下一次请求就会被服务端纠正回来。
 */
public final class StratagemReadiness {

    private StratagemReadiness() {
    }

    /**
     * 这一件战备能不能用。
     * <p>
     * <b>只吃客户端也拿得到的三个数</b>（{@code StratagemLoadoutPayload.Entry} 里就有）：
     * 是不是无限次、剩余闸门 tick、剩余次数。服务端
     * {@code StratagemPlayerState.usability()} 必须与它**逐点一致** ——
     * 离线自测里有一条镜像断言盯着这件事。
     * <p>
     * ⚠️⚠️ <b>两种冷却模式的闸门不是同一条式子，所以必须知道是哪一种。</b>
     * 第一版这里写成"次数不为 0 且闸门已开"，对 CHARGES 模式是**错的** ——
     * CHARGES 模式下 {@code remainingGateTicks} 是"下一格回充还要多久"，
     * 与"现在能不能叫"无关（{@code usability} 只看次数）。有次数就能叫，哪怕
     * 回充计时还在跑。
     * <p>
     * <b>模式从 {@code maxCharges} 读出来</b>（{@code < 0} 即无限次 ⟹ COOLDOWN），
     * 因为 loadout 条目里没有 rechargeMode 字段。这条推导之所以成立，是因为
     * {@code StratagemValidator} **强制两者等价**（CHARGES 不许写 -1、
     * COOLDOWN 不许写有限次）—— 那个校验是这里的前提，不是巧合。
     *
     * @param unlimitedCharges   {@code Entry.maxCharges() < 0}
     * @param remainingGateTicks 剩余闸门 tick，&le; 0 表示闸门已开
     * @param charges            剩余次数，0 = 没次数；负数 = 无限
     */
    public static boolean gateOpen(boolean unlimitedCharges, int remainingGateTicks, int charges) {
        if (charges == 0) {
            // 没次数。COOLDOWN 模式下次数恒为 -1，走不到这里 —— 所以这一条
            // 只对 CHARGES 生效，正是 {@code usability} 的 NO_CHARGES。
            return false;
        }
        if (unlimitedCharges) {
            // COOLDOWN：次数无限，唯一的闸门是"上一次呼叫之后过了多久"。
            return remainingGateTicks <= 0;
        }
        // CHARGES：有次数就能叫，回充计时不构成闸门。
        return true;
    }

    /**
     * HUD 与输入闸门该把阶段显示成哪一个。
     * <p>
     * <b>唯一一处对服务端状态的"改写"</b>（客户端不加载战备 JSON，阶段是服务端下发的）。
     * 之所以要改写：冷却期间服务端**不下发任何东西**（禁止每 tick 同步），
     * 所以本地倒计时归零之后不会有新的状态包把阶段推回 {@code IDLE}。
     * 照原样显示的话，玩家会看到"冷却 0.0 秒"永久挂在屏幕上。
     * <p>
     * <b>"就绪"有两个来源，缺一不可：</b>
     * <ul>
     *   <li>{@code remainingDuration <= 0} —— 本地倒计时归零（原来的判据）；</li>
     *   <li>{@code anyReady} —— 清单里**已经有别的**战备能用了。</li>
     * </ul>
     * 只看前者是不够的：{@code remainingDuration} 只是 **displayId 那一件**的倒计时，
     * 而 displayId 是"最后一个打完的呼叫"（见 {@code StratagemService.finishCall}）。
     * 三个战备冷却长度不同时，玩家等的那件早就好了，读数还在倒最长的那件。
     * <p>
     * <b>只折 COOLDOWN。</b> 其余阶段（含 {@code BEACON_ACTIVE} / {@code CALLING_IN} /
     * {@code EXECUTING}）描述的是**在天上的呼叫**，不能被折成"空闲" —— 那会让玩家
     * 以为什么都没发生。这些阶段下要开始新输入，由闸门那条"面板开着就补 begin()"的路负责。
     */
    public static StratagemPhase displayed(StratagemPhase phase, boolean anyReady,
                                           int remainingDuration) {
        if (phase == StratagemPhase.COOLDOWN && (anyReady || remainingDuration <= 0)) {
            return StratagemPhase.IDLE;
        }
        return phase;
    }

    /**
     * 按下一次方向键时，客户端**该发什么**。
     * <p>
     * <b>为什么这也要做成纯函数。</b> 闸门是"看得见就绪、按不动"那类 bug 的现场，
     * 而且已经错过两次。它原来的形态是一串 {@code if + continue} 嵌在
     * {@code StratagemClientTick.consumeDirection} 里 —— 客户端类进不了离线自测子集，
     * 于是只能靠实机试。搬到这里之后，整张决策表（含实测那条时间线）都能离线钉住。
     * <p>
     * <b>客户端只负责执行。</b> 这个函数不碰任何 MC 类型，也不知道包怎么发；
     * {@code consumeDirection} 拿到返回值之后照做即可。
     */
    public enum InputAction {
        /** 什么都不发 —— 这一下方向键是"走路 / 看东西"。 */
        NONE,
        /** 已经在输入会话里：只发方向键。 */
        DIRECTION,
        /** 没有会话、但有东西能用：先发 {@code begin()}，这一下按键成为序列第 1 格。 */
        BEGIN_AND_DIRECTION,
        /**
         * 没有会话、且一件都用不了：**只发 {@code begin()}**。
         * <p>
         * 服务端会回一条有用的原因（{@code ON_COOLDOWN} / {@code NO_CHARGES}，
         * 见 {@code StratagemService.begin} 的 {@code whyNothingUsable}）——
         * 那正是玩家此刻唯一该看到的东西。此时若再补一个方向键，服务端会回
         * {@code NOT_INPUTTING}，**把那条有用的原因顶掉**。
         */
        BEGIN
    }

    /**
     * 方向键的决策表。
     *
     * @param shown          {@link #displayed} 的结果 —— **必须与 HUD 读同一个值**
     * @param panelWanted    面板开着（关着时方向键纯粹是移动/视角）
     * @param keyAlsoMoves   这一下按键同时也是一个移动键（方向键可以绑到 WASD 上）
     * @param anyReady       清单里至少有一件能用
     */
    public static InputAction inputAction(StratagemPhase shown, boolean panelWanted,
                                          boolean keyAlsoMoves, boolean anyReady) {
        if (shown == StratagemPhase.INPUTTING) {
            return InputAction.DIRECTION;
        }
        // 球已经在手上 —— 这一下是"走路/看东西"，投掷走鼠标左键。
        if (shown == StratagemPhase.READY_TO_THROW) {
            return InputAction.NONE;
        }
        if (!panelWanted) {
            return InputAction.NONE;
        }
        // ⚠️ 这一下按键同时也是"往前走"时不接受它作为"开始输入"：分不清意图，
        //    而且会话一建立 `onMovementInput` 就会锁住移动（它只看 phase）——
        //    "开个面板走两步"会变成"被冻在原地"。这类玩家按 H 开面板即可
        //    （那条路直接发 begin()，由服务端明确建立会话）。
        if (keyAlsoMoves) {
            return InputAction.NONE;
        }
        // ⚠️ 这里**不能只认 IDLE**。阶段是一个字段，同时装着"玩家的输入会话"与
        //    "在飞呼叫的进度"；连丢几个战备之后它会停在 BEACON_ACTIVE / CALLING_IN /
        //    EXECUTING / COOLDOWN 上，而玩家这时恰恰应该能开始输下一个码。
        return anyReady ? InputAction.BEGIN_AND_DIRECTION : InputAction.BEGIN;
    }
}
