package com.myhd2.hd2weapons.stratagem;

import java.util.ArrayList;
import java.util.List;

/**
 * 输入序列的推进策略。
 * <p>
 * <b>为什么单独一个类。</b> 这段逻辑承载的是整个输入系统里最容易出错、也最不该靠实机去
 * 发现的那部分：候选集怎么按位过滤、输错之后重置成什么、什么时候算"走完了"、
 * 走完之后还要不要再验一次可用性、走到长度上界怎么办。
 * <p>
 * 把它放在 {@code StratagemService} 里的话，它会被 {@code ServerPlayer} / {@code BlastEntity}
 * 这些依赖拖住，<b>只能用起服务器来验证</b>。抽到这里之后它只依赖
 * {@link StratagemPlayerState} 与 {@link StratagemDefinition}，
 * 因此 {@code tools/sim_stratagem.py} 能用纯 JDK 把它整套策略跑一遍。
 * <p>
 * <b>它仍然是服务端逻辑。</b> 客户端只是把按键发上来；进度、候选集、判定全部在这里推进，
 * 而这里跑在服务端主线程上。
 */
public final class StratagemInputResolver {

    private StratagemInputResolver() {
    }

    /**
     * 推进一格输入。
     *
     * @param state 玩家状态（会被就地修改）
     * @param dir   本次方向
     * @param now   当前游戏 tick（用于重新校验冷却）
     * @param fresh 输错重置时要恢复到的候选集 —— 由调用方按<b>当前</b>冷却/次数现算，
     *              而不是沿用会话开始那一刻的列表。两者会在"输入期间冷却到点"时不同。
     * @return 本次输入的结果；{@link StratagemRejectReason#NONE} 表示被接受
     */
    public static StratagemRejectReason apply(StratagemPlayerState state, StratagemDirection dir,
                                              long now, List<StratagemDefinition> fresh) {
        if (state.phase() != StratagemPhase.INPUTTING) {
            return StratagemRejectReason.NOT_INPUTTING;
        }

        int index = state.entered().size();
        List<StratagemDefinition> remaining = new ArrayList<>();
        for (StratagemDefinition def : state.candidates()) {
            List<StratagemDirection> sequence = def.inputSequence();
            if (index < sequence.size() && sequence.get(index) == dir) {
                remaining.add(def);
            }
        }

        if (remaining.isEmpty()) {
            // 输错时的明确策略：**整个会话重置**，而不是"忽略这一下"。
            // 忽略会让玩家以为自己在正确的位置上继续输入，而服务端已经算到别处去了 ——
            // 那种不一致最难查，因为它只在"输错一次然后接着输"时出现。
            state.resetInput(fresh);
            return StratagemRejectReason.WRONG_INPUT;
        }

        state.pushInput(dir, remaining);
        int entered = state.entered().size();

        List<StratagemDefinition> complete = new ArrayList<>();
        for (StratagemDefinition def : remaining) {
            if (def.sequenceLength() == entered) {
                complete.add(def);
            }
        }
        if (!complete.isEmpty()) {
            if (complete.size() > 1) {
                // 数据里有两个战备的码完全相同。加载期校验已经拦过，这里是纵深防御 ——
                // 但"加载期拦过"不是"这里可以假设不会发生"：改过的客户端、手改的 config
                // 覆盖层、以及将来可能出现的运行时注册都会绕过校验。
                state.resetInput(fresh);
                return StratagemRejectReason.AMBIGUOUS_SEQUENCE;
            }
            StratagemDefinition def = complete.get(0);
            // 输入期间冷却可能到点、也可能刚好开始（另一次呼叫），所以在这里**再验一次**。
            StratagemRejectReason why = state.usability(def, now);
            if (why != StratagemRejectReason.NONE) {
                state.clearTransient();
                return why;
            }
            state.markReady(def.id());
            state.setDisplayId(def.id());
            return StratagemRejectReason.NONE;
        }

        if (entered >= StratagemDefinition.MAX_SEQUENCE_LENGTH) {
            // 走到长度上界还没匹配上任何一条 —— 只可能来自改过的客户端（正常路径上
            // 候选集里最短的那条已经会先匹配）。按输错处理。
            state.resetInput(fresh);
            return StratagemRejectReason.WRONG_INPUT;
        }

        state.setDisplayId(remaining.get(0).id());
        return StratagemRejectReason.NONE;
    }
}
