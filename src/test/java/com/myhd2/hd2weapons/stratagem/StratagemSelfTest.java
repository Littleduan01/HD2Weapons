package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.stratagem.StratagemReadiness.InputAction;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 战备核心逻辑的离线自测。
 * <p>
 * <b>由 {@code tools/sim_stratagem.py} 驱动</b>：它用纯 JDK 编译
 * {@code StratagemDirection} / {@code StratagemPhase} / {@code StratagemRejectReason} /
 * {@code StratagemDefinition} / {@code StratagemPayloadDefinition} / {@code StratagemPlayerState} /
 * {@code StratagemCall} / {@code StratagemInputResolver} / {@code StratagemValidator} /
 * {@code StratagemReadiness} 这十个类，
 * 外加 {@code tools/sim-stratagem-stubs/} 里 {@code ResourceLocation} 的最小替身，
 * 然后跑这个 {@code main}。不需要 Minecraft，不需要起服务器。
 * <p>
 * <b>为什么值得单独做这件事。</b> 输入序列的推进策略、冷却/次数的算术、单次执行守卫、
 * 数据校验规则、以及**"现在能不能输入"的判据与决策表** —— 这几样都是纯逻辑，
 * 也是这个系统里最容易写错的地方（差一格、重置不干净、回充多算一次、守卫顺序反了、
 * 判据读错了量）。它们不需要开服就能验证，而"需要开服才能验证"在实践中等于"不会被验证"。
 * <p>
 * <b>它不验证什么。</b> 实体生成、方块碰撞落点、伤害管线、归因、网络往返、客户端 HUD ——
 * 这些必须实机。本自测的结论标记是 {@code SIM VERIFIED}，不是 {@code RUNTIME}。
 */
public final class StratagemSelfTest {

    private static int checks;

    private StratagemSelfTest() {
    }

    public static void main(String[] args) {
        availabilityGatesObjectiveStratagems();
        directionCodec();
        sequenceResolvesToReady();
        wrongInputResetsWholeSession();
        wrongThenCorrectStillWorks();
        candidatesFilterByPosition();
        completeCodeRejectsFurtherInput();
        overlongInputIsRejected();
        completedButOnCooldownIsRefused();
        cooldownArithmetic();
        chargeArithmetic();
        refundArithmetic();
        phaseOwnership();
        callPhaseCannotClobberSession();
        retentionDecision();
        usabilityGates();
        readinessMirrorsServerGate();
        displayedPhaseTreatsAnyReadyAsReady();
        inputGateDecision();
        reportedTimelineReopensInput();
        singleExecutionGuard();

        validatorAcceptsGoodData();
        validatorRejectsEmptyRegistry();
        validatorRejectsDuplicateSequence();
        validatorRejectsPrefixSequence();
        validatorRejectsMissingPayload();
        validatorRejectsChargeContradiction();
        validatorRejectsCooldownWithCharges();
        validatorRejectsBadRadii();
        barrageFlagFollowsShellCount();
        payloadExtrasDefaultOff();
        concurrentCallsAllowed();
        validatorRejectsUnusablePayload();

        selfTargetingMode();
        validatorRulesForUtilityPayloads();
        packagedSequencesDoNotCollide();

        System.out.println("STRATAGEM SELF-TEST PASS: " + checks
                + " checks - input policy, cooldown/charges, single-execution guard, "
                + "definition validation, SELF targeting + UTILITY payloads");
    }

    // ------------------------------------------------------------------ 输入

    private static void directionCodec() {
        for (StratagemDirection dir : StratagemDirection.values()) {
            check(StratagemDirection.byIndex(dir.index()) == dir,
                    "byIndex(index) must round-trip for " + dir);
            check(StratagemDirection.byCode(dir.code()) == dir,
                    "byCode(code) must round-trip for " + dir);
            check(StratagemDirection.byCode(Character.toLowerCase(dir.code())) == dir,
                    "byCode must be case-insensitive for " + dir);
        }
        check(StratagemDirection.byIndex(-1) == null, "byIndex(-1) must be null");
        check(StratagemDirection.byIndex(StratagemDirection.count()) == null,
                "byIndex(count) must be null");
        check(StratagemDirection.byCode('X') == null, "byCode('X') must be null");
        check(StratagemDirection.count() == 4, "there must be exactly four directions");
    }

    private static void sequenceResolvesToReady() {
        StratagemDefinition def = def("hd2weapons:ops", "URDR");
        Session s = new Session(List.of(def));
        StratagemPlayerState state = s.state;
        check(state.phase() == StratagemPhase.INPUTTING, "beginSession must enter INPUTTING");

        check(s.in(StratagemDirection.UP) == StratagemRejectReason.NONE, "U must be accepted");
        check(state.entered().size() == 1, "progress must be 1 after U");
        check(s.in(StratagemDirection.RIGHT) == StratagemRejectReason.NONE, "R must be accepted");
        check(s.in(StratagemDirection.DOWN) == StratagemRejectReason.NONE, "D must be accepted");
        check(state.phase() == StratagemPhase.INPUTTING, "a 3-of-4 code must not be ready yet");
        check(s.in(StratagemDirection.RIGHT) == StratagemRejectReason.NONE,
                "the final R must be accepted");
        check(state.phase() == StratagemPhase.READY_TO_THROW,
                "a complete code must enter READY_TO_THROW");
        check(def.id().equals(state.pendingId()), "pendingId must be the matched stratagem");
        check(def.id().equals(state.displayId()), "displayId must be the matched stratagem");
    }

    private static void wrongInputResetsWholeSession() {
        StratagemDefinition def = def("hd2weapons:ops", "URDR");
        Session s = new Session(List.of(def));
        StratagemPlayerState state = s.state;

        check(s.in(StratagemDirection.LEFT) == StratagemRejectReason.WRONG_INPUT,
                "a wrong first direction must be refused");
        check(state.entered().isEmpty(), "a wrong input must clear the whole session, not skip one");
        check(state.phase() == StratagemPhase.INPUTTING,
                "the session must still be open after a reset");
        check(state.candidates().size() == 1, "the reset must restore the candidate set");

        s.in(StratagemDirection.RIGHT);
        check(state.entered().isEmpty(), "a second wrong input must also reset cleanly");
    }

    private static void wrongThenCorrectStillWorks() {
        StratagemDefinition def = def("hd2weapons:ops", "URDR");
        Session s = new Session(List.of(def));
        StratagemPlayerState state = s.state;

        s.in(StratagemDirection.UP);
        s.in(StratagemDirection.UP);
        check(state.entered().isEmpty(), "reset must happen on the wrong second input");

        for (StratagemDirection dir : def.inputSequence()) {
            s.in(dir);
        }
        check(state.phase() == StratagemPhase.READY_TO_THROW,
                "re-entering the code after a reset must still succeed");
    }

    private static void candidatesFilterByPosition() {
        StratagemDefinition a = def("hd2weapons:a", "UR");
        StratagemDefinition b = def("hd2weapons:b", "UL");
        Session s = new Session(List.of(a, b));
        StratagemPlayerState state = s.state;

        check(s.in(StratagemDirection.UP) == StratagemRejectReason.NONE, "U is shared");
        check(state.candidates().size() == 2, "both candidates must survive a shared first step");
        check(s.in(StratagemDirection.RIGHT) == StratagemRejectReason.NONE, "UR completes A");
        check(state.phase() == StratagemPhase.READY_TO_THROW, "UR must resolve to A");
        check(a.id().equals(state.pendingId()), "the resolved stratagem must be A");
    }

    private static void completeCodeRejectsFurtherInput() {
        StratagemDefinition def = def("hd2weapons:ops", "UR");
        Session s = new Session(List.of(def));
        StratagemPlayerState state = s.state;
        s.in(StratagemDirection.UP);
        s.in(StratagemDirection.RIGHT);
        check(state.phase() == StratagemPhase.READY_TO_THROW, "UR must be ready");
        check(s.in(StratagemDirection.DOWN) == StratagemRejectReason.NOT_INPUTTING,
                "input after completion must be refused, not silently ignored");
        check(state.phase() == StratagemPhase.READY_TO_THROW,
                "a refused late input must not disturb the ready state");
    }

    private static void overlongInputIsRejected() {
        // 9 步的序列：定义对象本身不限制长度（校验器管这件事），
        // 因此可以构造出"输入到上界还没匹配上"的情形。
        StratagemDefinition longDef = def("hd2weapons:long", "URDLURDLU");
        Session s = new Session(List.of(longDef));
        StratagemPlayerState state = s.state;
        StratagemRejectReason last = null;
        for (int i = 0; i < StratagemDefinition.MAX_SEQUENCE_LENGTH; i++) {
            last = s.in(longDef.inputSequence().get(i));
        }
        check(last == StratagemRejectReason.WRONG_INPUT,
                "reaching the length cap without a match must be refused");
        check(state.entered().isEmpty(), "the length-cap refusal must reset the session");
    }

    private static void completedButOnCooldownIsRefused() {
        StratagemDefinition def = def("hd2weapons:ops", "UR");
        Session s = new Session(List.of(def));
        StratagemPlayerState state = s.state;
        state.equip(def);
        s.in(StratagemDirection.UP);
        // 输入到一半，这个战备被另一次呼叫打进了冷却（例如 /hd2stratagem call）。
        state.applyCallCost(def, 0L);
        check(s.in(StratagemDirection.RIGHT) == StratagemRejectReason.ON_COOLDOWN,
                "availability must be re-checked at the moment the code completes");
        check(state.phase() == StratagemPhase.IDLE,
                "a refusal at completion must clear the session");
    }

    // ------------------------------------------------------------------ 冷却 / 次数

    private static void cooldownArithmetic() {
        StratagemDefinition def = def("hd2weapons:ops", "UR", 100, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemPlayerState state = newPlayer();
        state.equip(def);

        check(state.usability(def, 0L) == StratagemRejectReason.NONE, "no cooldown means usable");
        state.applyCallCost(def, 0L);
        check(state.remainingCooldown(def, 0L) == 100, "cooldown must start at cooldownTicks");
        check(state.remainingCooldown(def, 99L) == 1, "cooldown must tick down");
        check(state.remainingGateTicks(def, 0L) == 100,
                "in COOLDOWN mode the gate is the remaining cooldown");
        check(state.usability(def, 50L) == StratagemRejectReason.ON_COOLDOWN,
                "a cooling stratagem must be refused");
        check(state.remainingCooldown(def, 100L) == 0, "cooldown must end exactly at the tick");
        check(state.remainingGateTicks(def, 100L) == 0, "an expired cooldown has no gate");
        check(state.usability(def, 100L) == StratagemRejectReason.NONE,
                "an expired cooldown must make it usable again");
    }

    private static void chargeArithmetic() {
        StratagemDefinition def = def("hd2weapons:charges", "UR", 100, 3,
                StratagemDefinition.RechargeMode.CHARGES);
        StratagemPlayerState state = newPlayer();
        state.equip(def);

        check(state.chargesOf(def, 0L) == 3, "a freshly equipped CHARGES stratagem starts full");
        state.applyCallCost(def, 0L);
        check(state.chargesOf(def, 0L) == 2, "a call must consume one charge");
        check(state.chargesOf(def, 50L) == 2, "no recharge before the interval elapses");
        check(state.usability(def, 0L) == StratagemRejectReason.NONE,
                "CHARGES mode has no inter-call cooldown - a second call must be allowed");
        check(state.remainingGateTicks(def, 0L) == 100,
                "the gate is the recharge countdown, starting at cooldownTicks");
        check(state.remainingGateTicks(def, 30L) == 70, "the recharge countdown must tick down");
        check(state.chargesOf(def, 100L) == 3, "one charge must return at the interval");
        check(state.chargesOf(def, 100000L) == 3, "recharge must never exceed maxCharges");
        check(state.remainingGateTicks(def, 100L) == 0, "a full stratagem has no gate");

        // 用光次数：CHARGES 模式必须真的会耗尽，否则这个模式等于不存在。
        StratagemPlayerState drained = newPlayer();
        StratagemDefinition single = def("hd2weapons:single", "UR", 100, 1,
                StratagemDefinition.RechargeMode.CHARGES);
        drained.equip(single);
        drained.applyCallCost(single, 0L);
        check(drained.chargesOf(single, 0L) == 0, "a one-charge stratagem must be empty after use");
        check(drained.usability(single, 0L) == StratagemRejectReason.NO_CHARGES,
                "an empty CHARGES stratagem must report NO_CHARGES, not a cooldown");
        check(drained.usability(single, 100L) == StratagemRejectReason.NONE,
                "the charge must come back");

        // 次数够的时候可以连着叫 —— 这正是 CHARGES 与 COOLDOWN 的区别所在。
        StratagemPlayerState burst = newPlayer();
        StratagemDefinition three = def("hd2weapons:three", "UR", 100, 3,
                StratagemDefinition.RechargeMode.CHARGES);
        burst.equip(three);
        for (int i = 0; i < 3; i++) {
            check(burst.usability(three, 0L) == StratagemRejectReason.NONE,
                    "charge " + (i + 1) + " of 3 must be usable back-to-back");
            burst.applyCallCost(three, 0L);
        }
        check(burst.chargesOf(three, 0L) == 0, "three back-to-back calls must drain three charges");
        check(burst.usability(three, 0L) == StratagemRejectReason.NO_CHARGES,
                "the fourth call must be refused");
    }

    /**
     * 退还：{@code refundCallCost} 必须与 {@code applyCallCost} **严格互逆**。
     * <p>
     * <b>为什么值得单独测。</b> 代价现在记在**投出那一刻**（HD2 的冷却就是从扔出球开始），
     * 而"取消不掉冷却"的设计又要求 {@code cancel} 把它退回去。两个决定凑在一起，
     * 退还就必须既不退多也不退少：COOLDOWN 要退成"完全没在冷却"，
     * CHARGES 要退成一格**并且把刚推后的那条回充计时撤掉**。
     * <p>
     * 最后一条尤其容易错：只还格不撤计时的话，次数补满之后那条计时还挂在表里，
     * 虽然 {@code chargesOf} 在满格时会提前返回（不会真的多送次数），
     * 但它是一条再也不会被读到的垃圾条目 —— 实测没崩、日志没报，只有翻表才看得见。
     */
    private static void refundArithmetic() {
        // --- COOLDOWN：退干净 ---
        StratagemDefinition cool = def("hd2weapons:refund-cool", "UR", 100, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemPlayerState a = newPlayer();
        a.equip(cool);
        a.applyCallCost(cool, 0L);
        check(a.remainingCooldown(cool, 0L) == 100, "applying a cost must start the cooldown");
        check(a.usability(cool, 0L) == StratagemRejectReason.ON_COOLDOWN,
                "a charged stratagem must be refused");
        a.refundCallCost(cool, 0L);
        check(a.remainingCooldown(cool, 0L) == 0, "refunding must clear the cooldown");
        check(a.remainingGateTicks(cool, 0L) == 0, "a refunded stratagem must have no gate");
        check(a.usability(cool, 0L) == StratagemRejectReason.NONE,
                "a refunded stratagem must be usable again");

        // --- CHARGES：退一格 + 撤掉回充计时 ---
        StratagemDefinition ch = def("hd2weapons:refund-charges", "UR", 100, 3,
                StratagemDefinition.RechargeMode.CHARGES);
        StratagemPlayerState b = newPlayer();
        b.equip(ch);
        b.applyCallCost(ch, 0L);
        check(b.chargesOf(ch, 0L) == 2, "a call must consume one charge");
        b.refundCallCost(ch, 0L);
        check(b.chargesOf(ch, 0L) == 3, "refunding must give the charge back");
        check(b.remainingGateTicks(ch, 0L) == 0,
                "a refunded full stratagem must have no recharge gate");
        // 关键：补满之后**不能**在 100 tick 处再白送一格。
        check(b.chargesOf(ch, 100L) == 3, "a refunded full stratagem must not over-recharge");
        check(b.chargesOf(ch, 100000L) == 3, "a refunded stratagem must stay capped");

        // --- 退多了也不能超过上限 ---
        StratagemPlayerState c = newPlayer();
        c.equip(ch);
        c.refundCallCost(ch, 0L);
        check(c.chargesOf(ch, 0L) == 3, "refunding an unused stratagem must not exceed maxCharges");

        // --- 只退指定的那一个，别的定义不受影响 ---
        StratagemPlayerState d = newPlayer();
        StratagemDefinition one = def("hd2weapons:refund-one", "UR", 100, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemDefinition two = def("hd2weapons:refund-two", "DL", 100, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        d.equip(one);
        d.equip(two);
        d.applyCallCost(one, 0L);
        d.applyCallCost(two, 0L);
        d.refundCallCost(one, 0L);
        check(d.remainingCooldown(one, 0L) == 0, "refund must only clear the named stratagem");
        check(d.remainingCooldown(two, 0L) == 100,
                "the other stratagem must keep its cooldown");

        // --- 空指针防御：取消时定义查不到也不能炸 ---
        StratagemPlayerState e = newPlayer();
        e.refundCallCost(null, 0L);
        check(true, "refunding a null definition must be a no-op, not an NPE");
    }

    /**
     * 阶段的两个写入方必须能互相区分。
     * <p>
     * <b>为什么值得单独测。</b> {@code phase} 是**一个字段**，却被两相独立的事写：
     * 玩家自己的输入会话，和在飞呼叫的推进（炮弹落地 → {@code EXECUTING}；打完 →
     * {@code COOLDOWN}）。服务端靠 {@code isPlayerSession()} 决定"这个阶段能不能被
     * 呼叫推进覆盖" —— 判错就是实测反馈的"我明明凑好码、球在手上，突然投不出去了"。
     * <p>
     * 另一半是 {@code clearTransient()} 的落点：**还有呼叫在飞时它故意落到
     * {@code CALLING_IN} 而不是 {@code IDLE}**（面板上要显示"还在打"而不是"空闲"）。
     * 服务端的"会话复位"逻辑（{@code StratagemRuntime.resetSessionIfIdle}）
     * 依赖这个区分，所以把它钉在这里。
     */
    private static void phaseOwnership() {
        StratagemPlayerState state = newPlayer();
        check(!state.isPlayerSession(), "an idle state must not look like a player session");

        StratagemDefinition def = def("hd2weapons:phase", "UR");
        state.beginSession(List.of(def));
        check(state.isPlayerSession(), "INPUTTING is the player's own session");
        state.markReady(def.id());
        check(state.isPlayerSession(), "READY_TO_THROW is the player's own session");

        state.clearTransient();
        check(!state.isPlayerSession(), "a cleared session must stop looking like a session");
        check(state.phase() == StratagemPhase.IDLE,
                "with no call in flight a cleared session must be IDLE");

        // 呼叫推进写进来的阶段不算"玩家的会话"。
        state.setPhase(StratagemPhase.EXECUTING);
        check(!state.isPlayerSession(), "EXECUTING is driven by the call, not by the player");
        state.setPhase(StratagemPhase.COOLDOWN);
        check(!state.isPlayerSession(), "COOLDOWN is driven by the call, not by the player");

        // 还有呼叫在飞时，复位必须落到 CALLING_IN。
        StratagemPlayerState busy = newPlayer();
        busy.addActiveCall(UUID.randomUUID());
        busy.beginSession(List.of(def));
        check(busy.isPlayerSession(), "busy: the player may still be typing");
        busy.clearTransient();
        check(!busy.isPlayerSession(), "busy: the session must be gone");
        check(busy.phase() == StratagemPhase.CALLING_IN,
                "with a call still in flight a cleared session must fall back to CALLING_IN");
    }

    /**
     * **呼叫推进不能顶掉玩家自己的会话** —— 这条不变式现在由 {@code setCallPhase} 兜底。
     * <p>
     * <b>为什么值得单独测。</b> 实测反馈：「放出 380 后又输入了一个轨道精准拿在手里不放，
     * 等到 380 炮弹落地再想丢出去就丢不了了」。真因是 {@code armPayload}（**每一发落地
     * 都会跑**）无条件写 {@code EXECUTING}，把 {@code READY_TO_THROW} 顶掉 ——
     * 于是客户端 {@code holdingBall()} 判 false，左键不再被拦，球就"丢不出去"了。
     * <p>
     * 这条曾经是靠四个调用点各写一句 {@code if (!isPlayerSession())} 守的，
     * 漏了两个。现在守卫在唯一汇聚点，这个测试就是它的锁。
     */
    private static void callPhaseCannotClobberSession() {
        StratagemDefinition def = def("hd2weapons:clobber", "UR");
        StratagemPlayerState state = newPlayer();
        state.beginSession(List.of(def));
        state.setCallPhase(StratagemPhase.EXECUTING);
        check(state.phase() == StratagemPhase.INPUTTING,
                "a call-driven phase must not clobber INPUTTING");
        state.markReady(def.id());
        state.setCallPhase(StratagemPhase.CALLING_IN);
        check(state.phase() == StratagemPhase.READY_TO_THROW,
                "a call-driven phase must not clobber READY_TO_THROW");
        state.setCallPhase(StratagemPhase.COOLDOWN);
        check(state.phase() == StratagemPhase.READY_TO_THROW,
                "COOLDOWN must not clobber READY_TO_THROW either");
        check(state.isPlayerSession(), "the session must survive every call-driven write");

        // 没有会话时必须能写进去 —— 否则呼叫状态永远不更新（HUD 会一直显示上一次的）。
        StratagemPlayerState idle = newPlayer();
        idle.setCallPhase(StratagemPhase.BEACON_ACTIVE);
        check(idle.phase() == StratagemPhase.BEACON_ACTIVE,
                "with no session a call-driven phase must apply");
        idle.setCallPhase(StratagemPhase.COOLDOWN);
        check(idle.phase() == StratagemPhase.COOLDOWN, "and it must keep applying");

        // 会话驱动的 setPhase 不受守卫影响 —— 投出那一刻靠它把阶段交还给呼叫。
        idle.setPhase(StratagemPhase.IDLE);
        check(idle.phase() == StratagemPhase.IDLE,
                "the session-driven setter must stay unguarded");
    }

    /**
     * 保留判据：**只有"到点没有"这一条**。
     * <p>
     * <b>为什么值得单独测。</b> 它是"重连不会白刷冷却"（功能）和"表不会无限增长"
    正确性）这两件事的**同一个开关**：判宽了泄漏内存，判窄了冷却被刷。
     * <p>
     * <b>更要紧的是：判据必须与冷却表 / 次数表**无关**。</b>
     * 第一版读的是那两张表，而那些是**惰性求值**的 —— 纯读判不出"已回满但还没结算"
     * 这种中间态，于是那类记录永远清不掉。离线自测当时直接红了（附录 R.5）。
     * 下面第二段就是这个"别再退回读表"的锁。
     */
    private static void retentionDecision() {
        // ① 只有截止 tick 说话。
        StratagemPlayerState a = newPlayer();
        check(!a.hasAnythingToRemember(0L),
                "without a retention mark nothing may be retained");
        a.markRetained(100L);
        check(!a.hasAnythingToRemember(-1L),
                "an unknown clock must not retain anything (unbounded growth)");
        check(a.hasAnythingToRemember(0L), "inside the window it must be kept");
        check(a.hasAnythingToRemember(99L), "one tick before the deadline it must be kept");
        check(!a.hasAnythingToRemember(100L),
                "at the deadline it must be dropped (bounded table)");
        check(!a.hasAnythingToRemember(100000L),
                "long past the deadline it must be dropped");

        // ② 判据与冷却 / 次数表**无关** —— 否则又会退回"纯读惰性状态"的坑。
        StratagemDefinition cool = def("hd2weapons:retain-cool", "UR", 100, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemPlayerState b = newPlayer();
        b.equip(cool);
        b.applyCallCost(cool, 0L);
        check(!b.hasAnythingToRemember(0L),
                "a live cooldown alone must NOT decide retention (that read is lazy)");
        b.markRetained(50L);
        check(b.hasAnythingToRemember(0L), "the retention mark alone decides");
        check(!b.hasAnythingToRemember(50L), "and it still expires on time");

        StratagemDefinition ch = def("hd2weapons:retain-charges", "UR", 100, 3,
                StratagemDefinition.RechargeMode.CHARGES);
        StratagemPlayerState c = newPlayer();
        c.equip(ch);
        c.applyCallCost(ch, 0L);
        check(!c.hasAnythingToRemember(0L),
                "a pending recharge alone must NOT decide retention either");
        c.markRetained(50L);
        check(c.hasAnythingToRemember(0L), "again: the mark alone decides");

        // ③ 下限常量必须比当前最长冷却长 —— 否则冷却会在重连前就被丢掉。
        //    380mm = 4800 tick；这个断言是"以后有人把窗口调小"的护栏。
        check(StratagemPlayerState.RETAIN_WINDOW_TICKS >= 4800L,
                "the retention floor must cover the longest cooldown (380mm = 4800)");
    }

    private static void usabilityGates() {
        StratagemPlayerState state = newPlayer();
        StratagemDefinition def = def("hd2weapons:ops", "UR");

        check(state.usability(null, 0L) == StratagemRejectReason.UNKNOWN_STRATAGEM,
                "a null definition must be refused");
        check(state.usability(def, 0L) == StratagemRejectReason.NOT_EQUIPPED,
                "an unequipped stratagem must be refused");
        state.equip(def);
        check(state.usability(def, 0L) == StratagemRejectReason.NONE, "equipped and ready");

        StratagemDefinition disabled = disabledDef("hd2weapons:off", "UR");
        state.equip(disabled);
        check(state.usability(disabled, 0L) == StratagemRejectReason.DISABLED,
                "a disabled stratagem must be refused even when equipped");
    }

    // ------------------------------------------------------ 客户端就绪判据 / 显示阶段

    /**
     * 客户端的"能不能用"判据必须与服务端 {@code usability()} **逐点一致**。
     * <p>
     * <b>这条断言守的是真会出错的地方。</b> 这块已经错过两次（闸门读原始 phase、
     * displayPhase 只认 displayId 那一件的倒计时），而次差点又错在 CHARGES 模式上：
     * <b>两种模式的闸门不是同一条式子</b>（COOLDOWN 看冷却 / CHARGES 看次数），
     * 而客户端拿不到 rechargeMode，只能从 maxCharges 推。所以这里把
     * 两种模式 × 多个时刻 × 扣代价前后全排一遍。
     */
    private static void readinessMirrorsServerGate() {
        StratagemPlayerState state = newPlayer();
        // COOLDOWN：精准打击那种（1600 tick 冷却、无限次）。
        StratagemDefinition cooldownDef = def("hd2weapons:ops", "UR", 1600, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        // CHARGES：两格次数、200 tick 回充一格。
        StratagemDefinition chargeDef = def("hd2weapons:charges", "RD", 200, 2,
                StratagemDefinition.RechargeMode.CHARGES);
        state.equip(cooldownDef);
        state.equip(chargeDef);

        long[] probes = {0L, 1L, 100L, 199L, 200L, 201L, 400L, 800L, 1599L, 1600L, 9999L};
        for (long now : probes) {
            assertGateMirror(state, cooldownDef, now);
            assertGateMirror(state, chargeDef, now);
        }

        // 扣掉一次代价之后再看一遍 —— 这才是玩家真的会撞上的状态。
        state.applyCallCost(cooldownDef, 0L);
        state.applyCallCost(chargeDef, 0L);
        for (long now : probes) {
            assertGateMirror(state, cooldownDef, now);
            assertGateMirror(state, chargeDef, now);
        }
    }

    /**
     * 一件战备在 {@code now} 这一时刻：客户端判据 ⟺ 服务端 {@code usability() == NONE}。
     * <p>
     * 客户端判据吃的是 loadout 条目里那三个数，这里用服务端的读取器现取一遍 ——
     * 语义上等价于"服务端在下发那一刻把它们抄进包里"。
     */
    private static void assertGateMirror(StratagemPlayerState state, StratagemDefinition def,
                                         long now) {
        boolean client = StratagemReadiness.gateOpen(def.unlimitedCharges(),
                state.remainingGateTicks(def, now), state.chargesOf(def, now));
        boolean server = state.usability(def, now) == StratagemRejectReason.NONE;
        check(client == server,
                "client readiness must mirror the server gate for " + def.id() + " at t=" + now
                        + " (client=" + client + ", server=" + server + ")");
    }

    /**
     * 显示阶段：**"清单里已经有别的能用了"也算就绪**。
     * <p>
     * 这条是实测反馈那条 bug 的直接回归断言 —— 三个战备冷却长度不同
     * （精准 80 s / 380 与轨道火 240 s），而 {@code remainingDuration} 只是
     * displayId 那一件（最后打完的那次呼叫）的读数。
     */
    private static void displayedPhaseTreatsAnyReadyAsReady() {
        // ① displayId 那件还在倒 3600 tick，但别的已经好了 → 必须显示 IDLE，
        //    否则输入闸门会把方向键吞掉（「等精准冷却结束后还是打不了」）。
        check(StratagemReadiness.displayed(StratagemPhase.COOLDOWN, true, 3600)
                        == StratagemPhase.IDLE,
                "another ready stratagem must make COOLDOWN display as IDLE");

        // ② 一件都没好、倒计时也没到 → 老老实实显示冷却。
        check(StratagemReadiness.displayed(StratagemPhase.COOLDOWN, false, 3600)
                        == StratagemPhase.COOLDOWN,
                "COOLDOWN must stay COOLDOWN while nothing is ready");

        // ③ 倒计时归零（原来的判据，不能丢）。
        check(StratagemReadiness.displayed(StratagemPhase.COOLDOWN, false, 0)
                        == StratagemPhase.IDLE,
                "an expired countdown must still display as IDLE");

        // ④ 其余阶段**一律不动** —— 尤其"有打击在天上"不能被折成"空闲"，
        //    那会让玩家以为什么都没发生。
        for (StratagemPhase phase : StratagemPhase.values()) {
            if (phase == StratagemPhase.COOLDOWN) {
                continue;
            }
            check(StratagemReadiness.displayed(phase, true, 3600) == phase,
                    "only COOLDOWN may be folded, but " + phase + " was rewritten (anyReady)");
            check(StratagemReadiness.displayed(phase, false, 0) == phase,
                    "only COOLDOWN may be folded, but " + phase + " was rewritten (expired)");
        }
    }

    /**
     * 方向键的**整张决策表**逐格断言。
     * <p>
     * 闸门是"看得见就绪、按不动"那类 bug 的现场，已经错过两次；它现在是一张纯函数表
     * （{@code StratagemReadiness.inputAction}），所以每一格都能离线钉住 ——
     * 而"需要开服才能验证"在实践中等于"不会被验证"。
     */
    private static void inputGateDecision() {
        // 已经在输入会话里 → 只发方向键。面板开没开、有没有东西能用都不影响。
        check(gate(StratagemPhase.INPUTTING, true, false, true) == InputAction.DIRECTION,
                "an open session must just forward the direction");
        check(gate(StratagemPhase.INPUTTING, false, true, false) == InputAction.DIRECTION,
                "an open session must keep working even with the panel closed");

        // 球已经在手上 → 什么都不发（投掷走鼠标左键）。
        check(gate(StratagemPhase.READY_TO_THROW, true, false, true) == InputAction.NONE,
                "a ball in hand must not turn a direction key into an input");

        // 面板没开 → 什么都不发（方向键是移动/视角）。
        check(gate(StratagemPhase.IDLE, false, false, true) == InputAction.NONE,
                "with the panel closed a direction key must produce no traffic");

        // 这一下按键同时是移动键 → 不接受它作为"开始输入"（否则会被锁住移动）。
        check(gate(StratagemPhase.IDLE, true, true, true) == InputAction.NONE,
                "a key that also moves must not start an input session");

        // 面板开着、没有会话、有东西能用 → begin + direction（这一下不白按）。
        check(gate(StratagemPhase.IDLE, true, false, true) == InputAction.BEGIN_AND_DIRECTION,
                "the first keystroke must open a session AND count as step 1");

        // 面板开着、没有会话、一件都用不了 → **只** begin，让服务端把原因说出来。
        check(gate(StratagemPhase.IDLE, true, false, false) == InputAction.BEGIN,
                "with nothing usable the gate must only ask the server for a reason");

        // ⚠️ 关键：**在飞呼叫的阶段也必须能开始输入** —— 这正是实测那条 bug 的现场。
        //    旧版只认 IDLE，这四个阶段下方向键被静默吞掉。
        for (StratagemPhase phase : new StratagemPhase[]{
                StratagemPhase.BEACON_ACTIVE, StratagemPhase.CALLING_IN,
                StratagemPhase.EXECUTING, StratagemPhase.COOLDOWN}) {
            check(gate(phase, true, false, true) == InputAction.BEGIN_AND_DIRECTION,
                    phase + " with something ready must still start a new input");
        }
    }

    /** 决策表的一格。 */
    private static InputAction gate(StratagemPhase shown, boolean panel, boolean keyAlsoMoves,
                                    boolean anyReady) {
        return StratagemReadiness.inputAction(shown, panel, keyAlsoMoves, anyReady);
    }

    /**
     * 实测那条时间线的离线复现：**连丢三个，等最早那件（精准 80 s）冷却结束**。
     * <p>
     * 三个战备的冷却长度不同（精准 1600 tick / 380 与轨道火 4800 tick），
     * 而服务端下发的 {@code duration} 是 **displayId 那一件**（最后打完的呼叫）的剩余冷却 ——
     * 所以"等精准冷却结束"这件事，在只认那个读数的旧判据里**永远等不到**。
     * <p>
     * 实测原文：「丢了一个精准然后又丢了 380 和轨道火，开着战备栏等精准冷却结束后
     * 还是打不了」。
     */
    private static void reportedTimelineReopensInput() {
        StratagemPlayerState state = newPlayer();
        StratagemDefinition precision = def("hd2weapons:precision", "RRU", 1600, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemDefinition barrage = def("hd2weapons:barrage", "RDUULDD", 4800, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemDefinition napalm = def("hd2weapons:napalm", "RRDLRU", 4800, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        List<StratagemDefinition> all = List.of(precision, barrage, napalm);
        state.equip(precision);
        state.equip(barrage);
        state.equip(napalm);

        // 连丢三个：t=0 精准 / t=200 380 / t=400 轨道火（代价记在**投出那一刻**）。
        state.applyCallCost(precision, 0L);
        state.applyCallCost(barrage, 200L);
        state.applyCallCost(napalm, 400L);

        // 客户端手里那个**会骗人的量**：displayId = 最后打完的轨道火，
        // 约 t=1000 时下发 3800，到 t=1600 本地还剩 3200。
        int staleCountdown = 3200;

        // ── 精准冷却结束**前 1 tick**：一件都没好 ──
        check(!anyReadyAt(state, all, 1599L), "nothing must be ready at t=1599");
        StratagemPhase before = StratagemReadiness.displayed(
                StratagemPhase.COOLDOWN, anyReadyAt(state, all, 1599L), staleCountdown);
        check(before == StratagemPhase.COOLDOWN, "the panel must still read COOLDOWN at t=1599");
        check(gate(before, true, false, anyReadyAt(state, all, 1599L)) == InputAction.BEGIN,
                "at t=1599 the gate may only ask the server why (begin only, no direction)");

        // ── 精准冷却结束那一刻：实测里"等精准冷却结束"就是这一点 ──
        check(anyReadyAt(state, all, 1600L), "the precision strike must be ready at t=1600");
        StratagemPhase after = StratagemReadiness.displayed(
                StratagemPhase.COOLDOWN, anyReadyAt(state, all, 1600L), staleCountdown);
        check(after == StratagemPhase.IDLE,
                "the panel must turn ready when the SHORTEST cooldown ends");
        check(gate(after, true, false, anyReadyAt(state, all, 1600L))
                        == InputAction.BEGIN_AND_DIRECTION,
                "at t=1600 the gate must send begin()+direction() - the first code keystroke");

        // ── 对照：旧判据（只看 displayId 那一件的倒计时）在 t=1600 仍然说"冷却中" ──
        //    这就是实测里"等精准冷却结束了还是打不了"的直接原因：
        //    玩家要等的是 1600，读数却在倒 4800（多等 160 秒）。
        check(StratagemReadiness.displayed(StratagemPhase.COOLDOWN, false, staleCountdown)
                        == StratagemPhase.COOLDOWN,
                "the old rule (displayId countdown only) would still block input at t=1600");
    }

    /** 清单里有没有一件在 {@code now} 能用 —— 用服务端的读取器现取一遍。 */
    private static boolean anyReadyAt(StratagemPlayerState state,
                                      List<StratagemDefinition> defs, long now) {
        for (StratagemDefinition def : defs) {
            if (StratagemReadiness.gateOpen(def.unlimitedCharges(),
                    state.remainingGateTicks(def, now), state.chargesOf(def, now))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判据的模式推导有个前提：{@code maxCharges == -1} **恰好等价于** COOLDOWN 模式。
     * <p>
     * {@code StratagemLoadoutPayload.Entry} 不带 rechargeMode，客户端只能从
     * {@code maxCharges} 推；而两种模式的闸门不是同一条式子。所以校验器必须
     * 把两个方向都拦死 —— 这一条补的是原来缺的那一半。
     */
    private static void validatorRejectsCooldownWithCharges() {
        List<String> errors = new ArrayList<>();
        StratagemDefinition bad = new StratagemDefinition(key("hd2weapons:bad"), "bad",
                StratagemDefinition.Category.ORBITAL,
                List.of(StratagemDirection.UP, StratagemDirection.RIGHT),
                40, 1800, 3, StratagemDefinition.RechargeMode.COOLDOWN,
                StratagemDefinition.TargetingMode.THROWN_BEACON, key("hd2weapons:ops_payload"),
                true, false, "test");
        StratagemValidator.validate(
                Map.of(key("hd2weapons:bad"), bad),
                Map.of(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload")),
                errors);
        check(errors.stream().anyMatch(e -> e.contains("rechargeMode=COOLDOWN")),
                "COOLDOWN with finite charges must be rejected, got " + errors);
    }

    // ------------------------------------------------------------------ 单次执行

    private static void singleExecutionGuard() {
        StratagemDefinition def = def("hd2weapons:ops", "UR", 89, -1,
                StratagemDefinition.RechargeMode.COOLDOWN);
        StratagemPayloadDefinition payload = payload("hd2weapons:ops_payload");
        StratagemCall call = new StratagemCall(UUID.randomUUID(), UUID.randomUUID(), def, payload,
                null, 0L);

        check(call.claimExecution(), "the first execution claim must succeed");
        check(!call.claimExecution(), "a second execution claim must be refused");
        check(call.executed(), "the call must be marked executed");

        StratagemCall second = new StratagemCall(UUID.randomUUID(), UUID.randomUUID(), def, payload,
                null, 0L);
        check(second.markLanded(10L), "the first landing must be recorded");
        check(!second.markLanded(20L), "a duplicate landing must not re-time the payload");
        check(second.landedTick() == 10L, "landedTick must be the first landing");
        check(second.executeAtTick() == 10L + 89L + 0L,
                "executeAtTick must be landedTick + callIn + payload delay");
        check(!second.due(10L + 89L - 1L), "the payload must not be due early");
        check(second.due(10L + 89L), "the payload must be due exactly at executeAtTick");
        second.claimExecution();
        check(!second.due(10L + 89L + 100L), "an executed call must never be due again");
    }

    // ------------------------------------------------------------------ 校验器

    private static void validatorAcceptsGoodData() {
        List<String> errors = new ArrayList<>();
        StratagemValidator.validate(
                Map.of(key("hd2weapons:ops"), def("hd2weapons:ops", "URDR")),
                Map.of(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload")),
                errors);
        check(errors.isEmpty(), "a well-formed data set must validate cleanly, got " + errors);
    }

    private static void validatorRejectsEmptyRegistry() {
        List<String> errors = new ArrayList<>();
        StratagemValidator.validate(Map.of(), Map.of(), errors);
        check(!errors.isEmpty(), "an empty definition table must be an error");
    }

    private static void validatorRejectsDuplicateSequence() {
        List<String> errors = new ArrayList<>();
        Map<ResourceLocation, StratagemDefinition> defs = new LinkedHashMap<>();
        defs.put(key("hd2weapons:a"), def("hd2weapons:a", "URDR"));
        defs.put(key("hd2weapons:b"), def("hd2weapons:b", "URDR"));
        StratagemValidator.validate(defs,
                Map.of(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload")), errors);
        check(errors.stream().anyMatch(e -> e.contains("重复")),
                "two enabled stratagems with the same code must be rejected, got " + errors);
    }

    private static void validatorRejectsPrefixSequence() {
        List<String> errors = new ArrayList<>();
        Map<ResourceLocation, StratagemDefinition> defs = new LinkedHashMap<>();
        defs.put(key("hd2weapons:short"), def("hd2weapons:short", "UR"));
        defs.put(key("hd2weapons:long"), def("hd2weapons:long", "URDR"));
        StratagemValidator.validate(defs,
                Map.of(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload")), errors);
        check(errors.stream().anyMatch(e -> e.contains("前缀")),
                "a code that is a prefix of another must be rejected, got " + errors);
    }

    private static void validatorRejectsMissingPayload() {
        List<String> errors = new ArrayList<>();
        StratagemValidator.validate(
                Map.of(key("hd2weapons:ops"), def("hd2weapons:ops", "URDR")),
                Map.of(),
                errors);
        check(errors.stream().anyMatch(e -> e.contains("payloadId")),
                "a definition pointing at a missing payload must be rejected, got " + errors);
    }

    private static void validatorRejectsChargeContradiction() {
        List<String> errors = new ArrayList<>();
        StratagemDefinition bad = new StratagemDefinition(key("hd2weapons:bad"), "bad",
                StratagemDefinition.Category.ORBITAL,
                List.of(StratagemDirection.UP, StratagemDirection.RIGHT),
                40, 1800, -1, StratagemDefinition.RechargeMode.CHARGES,
                StratagemDefinition.TargetingMode.THROWN_BEACON, key("hd2weapons:ops_payload"),
                true, false, "test");
        StratagemValidator.validate(
                Map.of(key("hd2weapons:bad"), bad),
                Map.of(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload")),
                errors);
        check(errors.stream().anyMatch(e -> e.contains("CHARGES")),
                "CHARGES with unlimited charges must be rejected, got " + errors);
    }

    private static void validatorRejectsBadRadii() {
        List<String> errors = new ArrayList<>();
        // 内半径 12 > 外半径 4
        StratagemPayloadDefinition bad = new StratagemPayloadDefinition(
                key("hd2weapons:bad"), StratagemPayloadDefinition.Kind.ORBITAL_STRIKE,
                0.0F, 0.0F, 0,
                1000.0F, 4.0F, 12.0F,
                6, 0, 1, 0.0F, 0, 1, 0, 0.0F, 0.0F, 0.0F, 0.0F, 0, null, "test");
        Map<ResourceLocation, StratagemPayloadDefinition> payloads = new LinkedHashMap<>();
        payloads.put(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload"));
        payloads.put(key("hd2weapons:bad"), bad);
        StratagemValidator.validate(
                Map.of(key("hd2weapons:ops"), def("hd2weapons:ops", "URDR")),
                payloads,
                errors);
        check(errors.stream().anyMatch(e -> e.contains("内半径")),
                "an inner radius larger than the outer must be rejected, got " + errors);
    }

    private static void validatorRejectsUnusablePayload() {
        List<String> errors = new ArrayList<>();
        StratagemPayloadDefinition empty = new StratagemPayloadDefinition(
                key("hd2weapons:empty"), StratagemPayloadDefinition.Kind.ORBITAL_STRIKE,
                0.0F, 0.0F, 0, 0.0F, 0.0F, 0.0F, 0, 0, 1, 0.0F, 0, 1, 0,
                0.0F, 0.0F, 0.0F, 0.0F, 0, null, "test");
        Map<ResourceLocation, StratagemPayloadDefinition> payloads = new LinkedHashMap<>();
        payloads.put(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload"));
        payloads.put(key("hd2weapons:empty"), empty);
        StratagemValidator.validate(
                Map.of(key("hd2weapons:ops"), def("hd2weapons:ops", "URDR")),
                payloads,
                errors);
        check(errors.stream().anyMatch(e -> e.contains("不会造成任何效果")),
                "a payload with no direct and no explosion damage must be rejected, got " + errors);
    }

    // ------------------------------------------------------------------ SELF / UTILITY

    /**
     * {@code targetingMode=SELF} 与 {@code kind=UTILITY} 的**模式层**断言。
     * <p>
     * <b>为什么值得单独测。</b> 这两个值原先在 schema 里是"预留的合法值"，
     * 也就是**数据里能写、代码里没人认**。这类占位值最坏的失败方式不是报错，
     * 而是静默落回默认：{@code TargetingMode.parse} 在认不出来时返回
     * {@code THROWN_BEACON}，而 {@code parse} 只在 {@code valueOf} 抛异常时才走那条路 ——
     * 所以"枚举成员写错了名字"是被挡住的，但"成员存在而没人实现"不会。
     * 这一组断言钉的是后者：SELF 必须真的是 SELF，UTILITY 必须真的落回枚举。
     * <p>
     * <b>它不验证什么。</b> "不发球、不进主手、不占并发名额、事件真的发出去了"这些都要
     * {@code StratagemService}，而它引用 {@code ServerPlayer} —— 进不了这个纯 JDK 子集
     * （见 {@code tools/sim_stratagem.py} 的说明）。那部分标 {@code PENDING}，靠实机验证。
     */
    private static void selfTargetingMode() {
        check(StratagemDefinition.TargetingMode.parse("SELF")
                        == StratagemDefinition.TargetingMode.SELF,
                "targetingMode=SELF must parse to SELF and not fall back to the default");
        check(StratagemDefinition.TargetingMode.parse("self")
                        == StratagemDefinition.TargetingMode.SELF,
                "the targeting-mode parser must stay case-insensitive");
        check(StratagemDefinition.TargetingMode.parse("THROWN_BEACON")
                        == StratagemDefinition.TargetingMode.THROWN_BEACON,
                "THROWN_BEACON must keep parsing");
        check(StratagemDefinition.TargetingMode.parse(null)
                        == StratagemDefinition.TargetingMode.THROWN_BEACON,
                "a definition with no targetingMode must keep defaulting to THROWN_BEACON - "
                        + "every existing data file relies on it");
        check(StratagemDefinition.TargetingMode.parse("LASER_LOCK")
                        == StratagemDefinition.TargetingMode.LASER_LOCK,
                "LASER_LOCK must stay a legal schema value");

        // 模式不能吃掉定义的其他字段：SELF 定义照样有自己的码与身份。
        StratagemDefinition self = modeDef("hd2weapons:data_upload", "LRUUU",
                StratagemDefinition.TargetingMode.SELF, "hd2weapons:data_upload");
        check(self.targetingMode() == StratagemDefinition.TargetingMode.SELF,
                "a SELF definition must report SELF");
        check("LRUUU".equals(self.sequenceString()),
                "a SELF definition must keep its own input sequence");
        check(self.sequenceLength() <= StratagemDefinition.MAX_SEQUENCE_LENGTH,
                "the upload code must fit inside the 8-step cap");

        check(StratagemPayloadDefinition.Kind.parse("UTILITY")
                        == StratagemPayloadDefinition.Kind.UTILITY,
                "kind=UTILITY must parse to UTILITY");
        check(StratagemPayloadDefinition.Kind.parse(null)
                        == StratagemPayloadDefinition.Kind.ORBITAL_STRIKE,
                "a payload with no kind must keep defaulting to ORBITAL_STRIKE");

        StratagemPayloadDefinition utility = utilityPayload("hd2weapons:data_upload");
        check(!utility.hasDirect() && !utility.hasExplosion(),
                "a UTILITY payload must have no damage at all - its effect belongs to a listener");
        check(!utility.breaksTerrain() && !utility.isIncendiary(),
                "a UTILITY payload must not carve or ignite either");
    }

    /**
     * {@code kind=UTILITY} 的校验规则：**它是反过来的一条**。
     * <p>
     * 普通载荷必须造成点什么（"不会造成任何效果"是错误），而 UTILITY 必须**什么都不做**。
     * 三条都要钉住，因为放宽一半就是后门：
     * <ul>
     *   <li>SELF + UTILITY = 合法（这就是 {@code data_upload} 的组合）；</li>
     *   <li>UTILITY 里配了伤害 = 错误（SELF 在**呼叫者脚下**结算，那会炸到呼叫的人自己）；</li>
     *   <li>非 UTILITY 的空载荷 = **仍然**是错误（不能因为上面那条就把旧规则也放宽）。</li>
     * </ul>
     */
    private static void validatorRulesForUtilityPayloads() {
        ResourceLocation uploadId = key("hd2weapons:data_upload");
        StratagemDefinition self = modeDef("hd2weapons:data_upload", "LRUUU",
                StratagemDefinition.TargetingMode.SELF, "hd2weapons:data_upload");
        StratagemPayloadDefinition utility = utilityPayload("hd2weapons:data_upload");

        // ① SELF + UTILITY：合法。
        List<String> ok = new ArrayList<>();
        StratagemValidator.validate(Map.of(uploadId, self), Map.of(uploadId, utility), ok);
        check(ok.isEmpty(), "SELF + UTILITY must validate cleanly, got " + ok);

        // ② UTILITY 里配了伤害：错误。改的是 kind 而不是把伤害删掉，是最容易犯的那种错
        //    （"我从 380mm 那份复制过来的"），而它的后果是在自己脚下炸一发。
        StratagemPayloadDefinition armedUtility = new StratagemPayloadDefinition(
                uploadId, StratagemPayloadDefinition.Kind.UTILITY,
                0.0F, 0.0F, 0, 1000.0F, 12.0F, 4.0F, 6, 0,
                1, 0.0F, 0, 1, 0, 0.0F, 0.0F, 0.0F, 0.0F, 0, null, "test");
        List<String> armed = new ArrayList<>();
        StratagemValidator.validate(Map.of(uploadId, self), Map.of(uploadId, armedUtility), armed);
        check(armed.stream().anyMatch(e -> e.contains("UTILITY") && e.contains("呼叫的人自己")),
                "a UTILITY payload carrying real damage must be rejected - SELF detonates at the "
                        + "caller's own feet, got " + armed);

        // ③ 反过来：非 UTILITY 的空载荷不能因为 ② 也被放过。
        StratagemPayloadDefinition inertStrike = new StratagemPayloadDefinition(
                uploadId, StratagemPayloadDefinition.Kind.ORBITAL_STRIKE,
                0.0F, 0.0F, 0, 0.0F, 0.0F, 0.0F, 0, 0,
                1, 0.0F, 0, 1, 0, 0.0F, 0.0F, 0.0F, 0.0F, 0, null, "test");
        List<String> inert = new ArrayList<>();
        StratagemValidator.validate(Map.of(uploadId, self), Map.of(uploadId, inertStrike), inert);
        check(inert.stream().anyMatch(e -> e.contains("不会造成任何效果")),
                "an inert payload that is NOT declared UTILITY must still be rejected, got " + inert);

        // ④ THROWN_BEACON + UTILITY is a supported generic transport.
        StratagemDefinition beacon = modeDef("hd2weapons:thrown_utility", "U",
                StratagemDefinition.TargetingMode.THROWN_BEACON, "hd2weapons:data_upload");
        List<String> thrown = new ArrayList<>();
        StratagemValidator.validate(Map.of(key("hd2weapons:thrown_utility"), beacon),
                Map.of(uploadId, utility), thrown);
        check(thrown.isEmpty(),
                "a UTILITY payload on THROWN_BEACON must validate cleanly, got " + thrown);

        StratagemDefinition unsupported = modeDef("hd2weapons:laser_utility", "D",
                StratagemDefinition.TargetingMode.LASER_LOCK, "hd2weapons:data_upload");
        List<String> laser = new ArrayList<>();
        StratagemValidator.validate(Map.of(key("hd2weapons:laser_utility"), unsupported),
                Map.of(uploadId, utility), laser);
        check(laser.stream().anyMatch(e -> e.contains("UTILITY") && e.contains("THROWN_BEACON")),
                "UTILITY + LASER_LOCK must remain rejected, got " + laser);

        // ⑤ 刻意**不**拦的一种组合：SELF + 有伤害的载荷。
        //    那不是数据错误，那正是 SELF 的定义（在脚下炸）。校验器只负责让写的人
        //    必须显式写出来，而不是替他猜。
        StratagemDefinition selfStrike = modeDef("hd2weapons:self_strike", "U",
                StratagemDefinition.TargetingMode.SELF, "hd2weapons:ops_payload");
        List<String> selfArmed = new ArrayList<>();
        StratagemValidator.validate(Map.of(key("hd2weapons:self_strike"), selfStrike),
                Map.of(key("hd2weapons:ops_payload"), payload("hd2weapons:ops_payload")),
                selfArmed);
        check(selfArmed.isEmpty(),
                "a SELF stratagem with a real payload is legal by design, got " + selfArmed);
    }

    /**
     * <b>随包的四条输入序列一起校验。</b>
     * <p>
     * 这里的码与 payload id 是从 {@code data/hd2weapons/stratagems/*.json} **抄过来的**
     * （四份文件：RRU / RDUULDD / RRDLRU / 新的 LRUUU）。抄一遍是有意的：
     * 校验规则的权威在 {@code StratagemValidator}，而它只需要内存里的对象 ——
     * 这一条因此能在**离线**证明"新加的那条码不和已有的三条撞车，也不互为前缀"，
     * 而不是等到起服务器 reload 才发现整份快照被拒。
     * <p>
     * ⚠️ <b>真正的数据文件由 {@code tools/verify_stratagem_data.py} 校验</b>
     * （它直接读 JSON）。改了码就两边一起改 —— 这一条是"改数据时最容易忘的那一步"的护栏。
     */
    private static void packagedSequencesDoNotCollide() {
        Map<ResourceLocation, StratagemDefinition> defs = new LinkedHashMap<>();
        defs.put(key("hd2weapons:orbital_precision_strike"), modeDef(
                "hd2weapons:orbital_precision_strike", "RRU",
                StratagemDefinition.TargetingMode.THROWN_BEACON, "hd2weapons:orbital_precision"));
        defs.put(key("hd2weapons:orbital_380mm_he_barrage"), modeDef(
                "hd2weapons:orbital_380mm_he_barrage", "RDUULDD",
                StratagemDefinition.TargetingMode.THROWN_BEACON,
                "hd2weapons:orbital_380mm_he_barrage"));
        defs.put(key("hd2weapons:orbital_napalm_barrage"), modeDef(
                "hd2weapons:orbital_napalm_barrage", "RRDLRU",
                StratagemDefinition.TargetingMode.THROWN_BEACON, "hd2weapons:orbital_napalm"));
        defs.put(key("hd2weapons:data_upload"), modeDef(
                "hd2weapons:data_upload", "LRUUU",
                StratagemDefinition.TargetingMode.SELF, "hd2weapons:data_upload"));

        Map<ResourceLocation, StratagemPayloadDefinition> payloads = new LinkedHashMap<>();
        payloads.put(key("hd2weapons:orbital_precision"), payload("hd2weapons:orbital_precision"));
        payloads.put(key("hd2weapons:orbital_380mm_he_barrage"),
                payload("hd2weapons:orbital_380mm_he_barrage"));
        payloads.put(key("hd2weapons:orbital_napalm"), payload("hd2weapons:orbital_napalm"));
        payloads.put(key("hd2weapons:data_upload"), utilityPayload("hd2weapons:data_upload"));

        List<String> errors = new ArrayList<>();
        StratagemValidator.validate(defs, payloads, errors);
        check(errors.isEmpty(),
                "the packaged data set must validate cleanly - four unique, non-prefix codes and "
                        + "a UTILITY payload used by the only SELF stratagem, got " + errors);

        // 四条码必须互不相同（重复码在输入完成时会同时匹配两个战备）。
        java.util.Set<String> codes = new java.util.HashSet<>();
        for (StratagemDefinition def : defs.values()) {
            check(codes.add(def.sequenceString()),
                    "duplicate input sequence " + def.sequenceString());
        }
        check(codes.size() == 4, "there must be four distinct codes, got " + codes);
        check(codes.contains("LRUUU"),
                "the upload code must be the one the data file ships (wiki: left right up up up)");
        // 三条轨道战备都以 RIGHT 起手，上传码以 LEFT 起手 —— 这是"既不相等也不互为前缀"
        // 的直观来源，也是这一条断言值得单独写出来的原因：
        // 有一天有人把上传码改成 R 起手，前缀检查就会红，而不是等到实机"输码输不出来"。
        for (String code : List.of("RRU", "RDUULDD", "RRDLRU")) {
            check(code.startsWith("R"),
                    "the orbital codes start with RIGHT, which is why LRUUU cannot collide "
                            + "with " + code);
        }
        check("LRUUU".startsWith("L") && !"RRU".startsWith("L") && !"RRDLRU".startsWith("L")
                        && !"RDUULDD".startsWith("L"),
                "no existing code may start with LEFT either");
    }

    // ------------------------------------------------------------------ 夹具

    /**
     * 一次输入会话的测试夹具。
     * <p>
     * <b>为什么把 {@code fresh} 显式带进来。</b> 服务端在"输错重置"时用
     * {@code freshCandidates(state, now)} 现算一份<b>当前</b>可用的候选集，而不是沿用会话
     * 开始那一刻的列表。夹具如果偷懒拿"当前 candidates"当重置目标，就会在
     * "输错之后候选集本应收窄"这类断言上给出错误结论 —— 自测骗自己比没有自测更糟。
     */
    private static final class Session {
        final StratagemPlayerState state = newPlayer();
        final List<StratagemDefinition> fresh;

        Session(List<StratagemDefinition> fresh) {
            this.fresh = List.copyOf(fresh);
            // 服务端的候选集本身就是"装备了 && 启用 && 现在能用"，因此夹具也必须先装备 ——
            // 否则走完序列时那一次"再验一次可用性"会以 NOT_EQUIPPED 失败，
            // 测出来的就不是输入策略，而是夹具自己的漏洞。
            for (StratagemDefinition def : this.fresh) {
                state.equip(def);
            }
            state.beginSession(this.fresh);
        }

        StratagemRejectReason in(StratagemDirection dir) {
            return StratagemInputResolver.apply(state, dir, 0L, fresh);
        }
    }

    private static StratagemPlayerState newPlayer() {
        return new StratagemPlayerState(UUID.randomUUID());
    }

    private static ResourceLocation key(String id) {
        return ResourceLocation.tryParse(id);
    }

    private static StratagemDefinition def(String id, String code) {
        return def(id, code, 40, -1, StratagemDefinition.RechargeMode.COOLDOWN);
    }

    private static StratagemDefinition def(String id, String code, int cooldown, int charges,
                                           StratagemDefinition.RechargeMode mode) {
        return new StratagemDefinition(key(id), id, StratagemDefinition.Category.ORBITAL,
                sequence(code), 89, cooldown, charges, mode,
                StratagemDefinition.TargetingMode.THROWN_BEACON, key("hd2weapons:ops_payload"),
                true, true, "test");
    }

    private static StratagemDefinition disabledDef(String id, String code) {
        return new StratagemDefinition(key(id), id, StratagemDefinition.Category.ORBITAL,
                sequence(code), 89, 100, -1, StratagemDefinition.RechargeMode.COOLDOWN,
                StratagemDefinition.TargetingMode.THROWN_BEACON, key("hd2weapons:ops_payload"),
                false, false, "test");
    }

    /** 指定 targetingMode 与 payload 的定义。SELF / UTILITY 那一组断言用它。 */
    private static StratagemDefinition modeDef(String id, String code,
                                               StratagemDefinition.TargetingMode mode,
                                               String payloadId) {
        return new StratagemDefinition(key(id), id, StratagemDefinition.Category.ORBITAL,
                sequence(code), 89, 1800, -1, StratagemDefinition.RechargeMode.COOLDOWN,
                mode, key(payloadId), true, true, "test");
    }

    /**
     * 一个 UTILITY 载荷：**每个数值都是 0**，也就是"什么都不做"。
     * <p>
     * 这份夹具的形状就是 {@code data/hd2weapons/stratagem_payloads/data_upload.json} ——
     * 校验器会拦下任何非零值，所以这里不需要（也不允许）留一个"小伤害"占位。
     */
    private static StratagemPayloadDefinition utilityPayload(String id) {
        return new StratagemPayloadDefinition(key(id), StratagemPayloadDefinition.Kind.UTILITY,
                0.0F, 0.0F, 0, 0.0F, 0.0F, 0.0F, 0, 0,
                1, 0.0F, 0, 1, 0, 0.0F, 0.0F, 0.0F, 0.0F, 0, null, "test");
    }

    private static List<StratagemDirection> sequence(String code) {
        List<StratagemDirection> out = new ArrayList<>();
        for (char c : code.toCharArray()) {
            out.add(StratagemDirection.byCode(c));
        }
        return out;
    }

    private static StratagemPayloadDefinition payload(String id) {
        return new StratagemPayloadDefinition(key(id),
                StratagemPayloadDefinition.Kind.ORBITAL_STRIKE,
                4000.0F, 1.0F, 8, 1500.0F, 12.0F, 4.0F, 6, 0,
                1, 0.0F, 0, 1, 0, 0.0F, 0.0F, 0.0F, 0.0F, 0,
                key("hd2weapons:stratagem/orbital_precision_strike"), "test");
    }

    /**
     * 弹幕（380mm HE Barrage）：shellCount > 1 才算弹幕。
     * <p>
     * 这条断言看着很浅，但它守的是一个真会出错的地方 —— 服务端靠 {@code isBarrage()}
     * 决定"发几发"和"要不要等最后一发"，判错就是 15 发变 1 发，或者呼叫提前结束。
     */
    private static void barrageFlagFollowsShellCount() {
        StratagemPayloadDefinition single = payload("hd2weapons:single");
        check(!single.isBarrage(), "shellCount=1 must not be a barrage");
        StratagemPayloadDefinition many = new StratagemPayloadDefinition(
                key("hd2weapons:barrage"), StratagemPayloadDefinition.Kind.ORBITAL_BARRAGE,
                4000.0F, 1.0F, 8, 1500.0F, 12.0F, 4.0F, 6, 0,
                15, 18.0F, 20, 5, 90, 0.0F, 0.0F, 0.0F, 0.0F, 0, null, "test");
        check(many.isBarrage(), "shellCount=15 must be a barrage");
        check(many.shellCount() == 15, "shellCount must survive the record");
        check(many.barrageWaves() == 5, "barrageWaves must survive the record");
    }

    /**
     * 落点附加效果（地形破坏 / 点燃）**默认必须关闭**。
     * <p>
     * <b>为什么值得单独测。</b> 写的是"terrain destruction **默认关闭**"，
     * 更是要求精准打击**不做**地形破坏。默认值一旦被改成非 0，
     * 就是"每一发轨道打击都在拆地形"—— 不可逆，而且没人会立刻发现。
     * <p>
     * 另外守一条：{@code terrainRadius} 与 {@code igniteSeconds} 是两个**独立**开关，
     * 不能一个非 0 就带着另一个也生效（凝固汽油弹两者都有，380 只有前者）。
     */
    private static void payloadExtrasDefaultOff() {
        StratagemPayloadDefinition plain = payload("hd2weapons:plain");
        check(!plain.breaksTerrain(), "terrain destruction must default to OFF (§13)");
        check(!plain.isIncendiary(), "ignition must default to OFF");
        check(plain.terrainRadius() == 0.0F, "terrainRadius must default to exactly 0");
        check(plain.igniteSeconds() == 0.0F, "igniteSeconds must default to exactly 0");

        // 380mm：只炸地形，不点燃。
        StratagemPayloadDefinition he = new StratagemPayloadDefinition(
                key("hd2weapons:he"), StratagemPayloadDefinition.Kind.ORBITAL_BARRAGE,
                4000.0F, 1.0F, 8, 1500.0F, 12.0F, 4.0F, 6, 0,
                15, 18.0F, 20, 5, 90, 2.5F, 0.0F, 0.0F, 0.0F, 0, null, "test");
        check(he.breaksTerrain(), "380mm opts in to terrain destruction");
        check(!he.isIncendiary(), "380mm must NOT be incendiary");

        // 凝固汽油弹：两者都有。
        StratagemPayloadDefinition napalm = new StratagemPayloadDefinition(
                key("hd2weapons:napalm"), StratagemPayloadDefinition.Kind.ORBITAL_BARRAGE,
                500.0F, 1.0F, 5, 350.0F, 10.0F, 3.3F, 3, 0,
                25, 12.5F, 20, 5, 90, 2.0F, 4.0F, 10.0F, 300.0F, 4, null, "test");
        check(napalm.breaksTerrain() && napalm.isIncendiary(),
                "napalm must both carve and ignite");
        check(napalm.shellCount() == 25, "napalm = 5 salvos x 5 shells = 25");
        check(napalm.barrageWaves() == 5, "napalm = 5 salvos");

        // 上界常量必须真的能拦住"手滑多写一个 0"。
        check(StratagemPayloadDefinition.MAX_TERRAIN_RADIUS <= 8.0F,
                "the terrain radius cap must stay small - it is irreversible");

        // ---- 火伤害 / 火穿甲（HD2：Fire 100 + BurningHeavy 200 = 300，AP4）----
        check(!plain.fireHurts(), "fire damage must default to OFF");
        check(plain.fireDamage() == 0.0F, "fireDamage must default to exactly 0");
        check(plain.firePenetration() == 0, "firePenetration must default to 0");

        check(!he.fireHurts(), "380mm must not deal fire damage");
        check(napalm.fireHurts(), "napalm must deal fire damage");
        check(napalm.fireDamage() == 300.0F,
                "napalm fire damage must be the HD2 sum: Fire 100 + BurningHeavy 200");
        check(napalm.firePenetration() == 4,
                "napalm fire AP must be HD2's Heavy = AP4");
        // 火伤害必须**同时**有伤害和时长 —— 只有伤害没时长等于永远结算不到。
        check(napalm.isIncendiary(), "napalm must also be incendiary (igniteSeconds > 0)");
        // 反过来：只有时长没伤害是允许的（纯表现），但 fireHurts 必须是 false。
        StratagemPayloadDefinition visualOnly = new StratagemPayloadDefinition(
                key("hd2weapons:visual"), StratagemPayloadDefinition.Kind.ORBITAL_BARRAGE,
                100.0F, 1.0F, 3, 100.0F, 5.0F, 2.0F, 3, 0,
                5, 8.0F, 20, 1, 0, 0.0F, 4.0F, 0.0F, 0.0F, 0, null, "test");
        check(visualOnly.isIncendiary() && !visualOnly.fireHurts(),
                "a fire with no damage is allowed - it must just not claim to hurt");

        // ---- 地火时长：与"活物被点着多久"分开 ----
        // 没配 groundFireSeconds 时必须**回落到 igniteSeconds** ——
        // 否则已有数据（380mm / 精准打击）会突然变成"地上不烧"。
        check(visualOnly.groundFireSeconds() == 0.0F,
                "groundFireSeconds must default to 0 (meaning: reuse igniteSeconds)");
        check(visualOnly.effectiveGroundFireSeconds() == 4.0F,
                "without an explicit value it must fall back to igniteSeconds");
        check(napalm.groundFireSeconds() == 10.0F,
                "napalm must set an explicit ground fire duration");
        check(napalm.effectiveGroundFireSeconds() == 10.0F,
                "napalm's ground fire must outlast its 4s ignite duration");
        // 这一条是本次实测反馈的核心：**地火必须比"点燃活物"更久** ——
        // 弹幕结束后地面还要烧一会儿。
        check(napalm.effectiveGroundFireSeconds() > napalm.igniteSeconds(),
                "ground fire must outlast the per-target ignite duration");
    }

    /**
     * 并发呼叫：允许多个并存（380mm 弹幕 + 轨道精准），但有上限。
     * <p>
     * 守的是实测反馈的那条需求 —— 旧版一次只允许一个呼叫，
     * 输入第二个码会被 {@code ALREADY_ACTIVE} 拒掉。
     */
    private static void concurrentCallsAllowed() {
        StratagemPlayerState state = new StratagemPlayerState(java.util.UUID.randomUUID());
        java.util.UUID a = java.util.UUID.randomUUID();
        java.util.UUID b = java.util.UUID.randomUUID();
        check(state.canStartAnotherCall(), "a fresh state must allow a call");
        check(state.addActiveCall(a), "the first call must register");
        check(state.addActiveCall(b), "the second call must register (380 + precision at once)");
        check(state.activeCallCount() == 2, "both calls must be tracked");
        check(state.hasActiveCall(a) && state.hasActiveCall(b), "both ids must be found");
        check(state.removeActiveCall(a), "removing one must succeed");
        check(state.activeCallCount() == 1 && !state.hasActiveCall(a),
                "only the other call may remain after removing one");
        // 上限：加满之后不能再加。
        while (state.canStartAnotherCall()) {
            state.addActiveCall(java.util.UUID.randomUUID());
        }
        check(!state.addActiveCall(java.util.UUID.randomUUID()),
                "the concurrency cap must reject once full");
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError("FAILED: " + message);
        }
    }

    // ================================================================== availability

    /**
     * Which mission stratagems a player's menu may list, and whether re-entry would be wasted.
     *
     * <p>{@link StratagemAvailability} is in the harness's {@code CORE_CLASSES} list because it is
     * pure JDK — a deliberate constraint, since a class that reaches for the registry cannot be
     * verified offline at all. These checks are the reason that constraint is worth keeping.
     */
    private static void availabilityGatesObjectiveStratagems() {
        StratagemAvailability.clear();
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        ResourceLocation upload = ResourceLocation.fromNamespaceAndPath("hd2weapons",
                "data_upload");
        ResourceLocation orbital = ResourceLocation.fromNamespaceAndPath("hd2weapons",
                "orbital_380mm_he_barrage");

        // The asymmetry that matters, and the reason the default is "hidden" rather than "shown":
        // a missing option is visible at the terminal and gets reported as a bug, while an option
        // that is shown everywhere looks normal and is discovered only by dialling a dead code.
        check(!StratagemAvailability.isListed(player, objectiveDef(upload)),
                "an objective stratagem must be hidden until something publishes an answer");

        // An ordinary stratagem is not this table's business and must never be filtered by it.
        check(StratagemAvailability.isListed(player, objectiveDef(orbital)),
                "a non-objective stratagem is always listed, whatever this table holds");

        check(StratagemAvailability.onAvailability(player, upload, true),
                "the first true is a change and must be reported as one");
        check(StratagemAvailability.isListed(player, objectiveDef(upload)),
                "after publishing true the option is listed");
        check(StratagemAvailability.onAvailability(player, upload, false),
                "withdrawing is a change too");
        check(!StratagemAvailability.isListed(player, objectiveDef(upload)),
                "and after false it is hidden again");

        // The return value is what keeps this off the hot path: a publisher that repeats itself —
        // and proximity is recomputed as the player walks — must not cause a packet every time.
        check(StratagemAvailability.onAvailability(player, upload, true), "re-arming after a false");
        check(!StratagemAvailability.onAvailability(player, upload, true),
                "a repeated true must report no change, or the loadout is re-broadcast for nothing");
        check(!StratagemAvailability.onAvailability(other, upload, false),
                "a repeated false must report no change either");

        // Per player: one person standing at the terminal must not put the option in everyone's menu.
        StratagemAvailability.clear();
        StratagemAvailability.onAvailability(player, upload, true);
        check(StratagemAvailability.isListed(player, objectiveDef(upload)), "the player sees it");
        check(!StratagemAvailability.isListed(other, objectiveDef(upload)),
                "and nobody else does");

        // In progress: the input half. Without it, re-dialling mid-upload burns a charge and starts
        // the cooldown, because resolveSelf applies the cost as soon as the stratagem is usable.
        check(!StratagemAvailability.isInProgress(player, objectiveDef(upload)),
                "nothing is in progress before anything says so");
        check(StratagemAvailability.progressOf(player, objectiveDef(upload)) == 0.0F,
                "and its progress reads as zero");
        StratagemAvailability.onInProgress(player, upload, true, 0.4F);
        check(StratagemAvailability.isInProgress(player, objectiveDef(upload)),
                "after publishing true, re-entry is refused");
        check(Math.abs(StratagemAvailability.progressOf(player, objectiveDef(upload)) - 0.4F)
                        < 1e-6F,
                "the fraction is carried for the bar to draw");
        StratagemAvailability.onInProgress(player, upload, true, 0.9F);
        check(Math.abs(StratagemAvailability.progressOf(player, objectiveDef(upload)) - 0.9F)
                        < 1e-6F,
                "a later sample overwrites the earlier one");
        StratagemAvailability.onInProgress(player, upload, true, 4.0F);
        check(StratagemAvailability.progressOf(player, objectiveDef(upload)) == 1.0F,
                "an out-of-range fraction is clamped, not trusted");
        StratagemAvailability.onInProgress(player, upload, false, 0.0F);
        check(!StratagemAvailability.isInProgress(player, objectiveDef(upload)),
                "after false, re-entry is allowed again");
        check(StratagemAvailability.progressOf(player, objectiveDef(upload)) == 0.0F,
                "and there is nothing left for the bar to draw");
        check(!StratagemAvailability.isInProgress(other, objectiveDef(upload)),
                "in-progress answers are per player as well");

        // Lifecycle: both tables are keyed by player id, so both must return to zero.
        StratagemAvailability.onAvailability(player, upload, true);
        StratagemAvailability.onInProgress(player, upload, true, 0.5F);
        StratagemAvailability.onInProgress(other, upload, true, 0.5F);
        check(StratagemAvailability.trackedPlayers() == 1,
                "one player answered for availability");
        check(StratagemAvailability.inProgressPlayers() == 2,
                "two players have something running");
        StratagemAvailability.forget(player);
        check(StratagemAvailability.trackedPlayers() == 0,
                "forget drops the availability record");
        check(StratagemAvailability.inProgressPlayers() == 1,
                "forget drops only that player's in-progress record");
        StratagemAvailability.clear();
        check(StratagemAvailability.trackedPlayers() == 0
                        && StratagemAvailability.inProgressPlayers() == 0,
                "clear returns both tables to zero");
    }

    /**
     * A definition carrying only the two fields the availability rules read.
     *
     * <p>{@link StratagemAvailability#isListed} takes a definition rather than an id — the id is the
     * key, but the <i>category</i> is what decides whether the key is consulted at all — so the check
     * needs one. Reaching into {@code StratagemRegistry} for the real definitions would drag Gson and
     * the resource manager into the harness, which is exactly what this file must not do.
     */
    private static StratagemDefinition objectiveDef(ResourceLocation id) {
        boolean objective = "data_upload".equals(id.getPath());
        return new StratagemDefinition(id, "test", objective
                ? StratagemDefinition.Category.OBJECTIVE
                : StratagemDefinition.Category.ORBITAL,
                List.of(StratagemDirection.LEFT), 0, 0, -1,
                StratagemDefinition.RechargeMode.COOLDOWN, StratagemDefinition.TargetingMode.SELF,
                id, true, false, "self-test");
    }
}
