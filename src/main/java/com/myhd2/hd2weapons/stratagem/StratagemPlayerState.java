package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 一个玩家的战备运行时状态。
 * <p>
 * 覆盖要求的五项：装备列表 / 当前输入会话 / 活动 call / 冷却表 / 次数状态。
 * <p>
 * <b>只存 UUID / {@link ResourceLocation} / 枚举 / 数字。</b> 没有任何
 * {@code ServerPlayer} 强引用 —— 持有它会让玩家实体在登出后无法回收，这是本项目
 * 在任务系统里已经踩过一次的坑（{@code ARCHITECTURE.md} §4.3）。
 * <p>
 * <b>冷却与次数是"惰性求值"的。</b> 每次读的时候按当前 tick 现算，而不是靠每 tick 递减。
 * 这样服务端<b>完全不需要扫描玩家</b>（明令禁止"每 tick 扫所有玩家"），
 * 也让"玩家掉线 10 分钟再上来"这种情形天然正确 —— 没有 tick 在跑，时间照样在走。
 * <p>
 * 代价是客户端 HUD 上的冷却读数是本地倒计时，可能与服务端差一两 tick。这是刻意的：
 * 显示可以飘，<b>权威在服务端</b>，下一次请求被接受或被拒绝时客户端会拿到真值并纠正。
 */
public final class StratagemPlayerState {

    /**
     * 一个玩家最多同时有几个呼叫在天上。
     * <p>
     * 需求是 2（380mm 弹幕 + 轨道精准）；给到 4 是留余量，同时也是防刷上限。
     */
    public static final int MAX_CONCURRENT_CALLS = 4;

    /**
     * 登出之后，这条记录最多再保留多久（tick）。5 分钟。
     * <p>
     * <b>为什么是一个固定窗口，而不是"精确算到最后一格回充"。</b>
     * 精确算需要 {@code maxCharges}，而这个类是 JDK-only 离线自测的子集
     * （见 {@code tools/sim_stratagem.py}），一引用 {@code StratagemRegistry}
     * 就编译不进那个子集。
     * <p>
     * 它是保留时长的**下限**（{@code StratagemRuntime.forgetPlayer} 还会按实际
     * 还挡着的冷却放宽），所以"以后有人加一个 10 分钟冷却"不用回来改这个常量。
     * <p>
     * 它同时保证了**一致性**：冷却、次数、装备这三样现在**一起**活过一次重连，
     * 而不是"看当时有没有冷却"。旧版是按"有没有冷却"决定留不留，
     * 于是 {@code /hd2stratagem take} 拿的装备时有时无 —— 玩家会读成随机丢东西。
     */
    public static final long RETAIN_WINDOW_TICKS = 20L * 60L * 5L;

    private final UUID playerId;

    /** 已装备的战备 id。用 {@link LinkedHashSet} 是为了让命令输出顺序稳定。 */
    private final Set<ResourceLocation> equipped = new LinkedHashSet<>();

    private StratagemPhase phase = StratagemPhase.IDLE;

    /** 本次输入会话已经输入的方向。 */
    private final List<StratagemDirection> entered = new ArrayList<>();

    /** 本次输入会话当前仍可能匹配的战备。 */
    private List<StratagemDefinition> candidates = List.of();

    /** READY_TO_THROW 阶段锁定的战备。 */
    private ResourceLocation pendingId;
    private String objectiveTarget, inputTarget;
    private String objectiveCaption="";
    public String objectiveCaption(){return objectiveCaption;}
    public boolean caption(String label) {
        String next=label==null?"":label;
        if(next.length()>24)throw new IllegalArgumentException("objective label");
        if(next.equals(objectiveCaption))return false;
        objectiveCaption=next;return true;
    }
    public String objectiveTarget() { return objectiveTarget; }
    public String inputTarget() { return inputTarget; }
    void target(String next) { objectiveTarget=next; }
    boolean targetMatches() { return java.util.Objects.equals(inputTarget,objectiveTarget); }

    /**
     * 当前要在 HUD / 命令里"代表这个玩家"的战备。
     * <p>
     * 与 {@link #pendingId} 分开：{@code pendingId} 只在 READY_TO_THROW 有意义，
     * 而冷却阶段仍然需要知道"刚才叫的是哪一个"才能显示剩余时间。
     */
    private ResourceLocation displayId;

    /** 进行中的 call（BEACON_ACTIVE / CALLING_IN / EXECUTING）。 */
    /**
     * 同时在飞的呼叫。
     * <p>
     * <b>为什么是集合而不是单个。</b> 实测反馈「可以同时放 380 和轨道精准」。
     * 旧版一次只允许一个呼叫（的「当前没有冲突 activation」），
     * 输入第二个码会被 {@code ALREADY_ACTIVE} 拒掉。
     * <p>
     * 用 {@code LinkedHashSet} 是为了「第一个 = 最早的那次」这个稳定顺序 ——
     * {@link #activeCallId()} 靠它给出一个用于显示的稳定值。
     */
    private final java.util.LinkedHashSet<UUID> activeCallIds = new java.util.LinkedHashSet<>();

    /**
     * 保留到哪个 tick。{@code Long.MIN_VALUE} = 不保留。
     * 登出时由 {@code StratagemRuntime.forgetPlayer} 算好，
     * 见 {@link #hasAnythingToRemember}。
     */
    private long retainUntilTick = Long.MIN_VALUE;

    /** 冷却结束的绝对 tick。没有条目 = 不在冷却。 */
    private final Map<ResourceLocation, Long> cooldownEndTick = new HashMap<>();

    /** 剩余次数（仅 {@code RechargeMode.CHARGES} 有意义）。 */
    private final Map<ResourceLocation, Integer> charges = new HashMap<>();

    /** 下一次回充的绝对 tick。 */
    private final Map<ResourceLocation, Long> nextRechargeTick = new HashMap<>();

    StratagemPlayerState(UUID playerId) {
        this.playerId = playerId;
    }

    public UUID playerId() {
        return playerId;
    }

    // ------------------------------------------------------------------ 装备

    public Set<ResourceLocation> equipped() {
        return java.util.Collections.unmodifiableSet(equipped);
    }

    public boolean isEquipped(ResourceLocation id) {
        return equipped.contains(id);
    }

    /**
     * 装备一个战备。
     *
     * @return 是否发生了变化（false = 本来就装备着）
     */
    public boolean equip(StratagemDefinition def) {
        if (!equipped.add(def.id())) {
            return false;
        }
        if (def.rechargeMode() == StratagemDefinition.RechargeMode.CHARGES) {
            // 新装备的按满次数起步。已经装备过的不会被重置 —— 这里只在 add 成功时跑。
            charges.putIfAbsent(def.id(), def.maxCharges());
        }
        return true;
    }

    /** 卸下。冷却与次数记录一并清掉，避免"卸了再装回来自动满次数"。 */
    public boolean unequip(ResourceLocation id) {
        boolean removed = equipped.remove(id);
        cooldownEndTick.remove(id);
        charges.remove(id);
        nextRechargeTick.remove(id);
        return removed;
    }

    // ------------------------------------------------------------------ 阶段

    public StratagemPhase phase() {
        return phase;
    }

    /**
     * 玩家**自己正在进行的一次输入 / 待投**。
     * <p>
     * <b>为什么需要它。</b> {@link #phase} 是**一个字段**，却同时被两件互相独立的事情写：
     * <ol>
     *   <li>玩家自己的输入会话（输入 → 就绪）；</li>
     *   <li>已经在天上的呼叫的推进（炮弹落地 → {@code EXECUTING}；打完 → {@code COOLDOWN}）。</li>
     * </ol>
     * 第 ② 类如果无条件写，就会把第 ① 类覆盖掉。玩家完全可能一边等 380 打完、
     * 一边已经凑好了下一个战备的码（手上正拿着要投的球）——
     * 这时候一个"最后一发落地"把阶段写成 {@code COOLDOWN}，那颗球就再也投不出去，
     * 然后被 {@code abortThrow} 收走，等于白输入一次。
     * <p>
     * 所以**凡是"由呼叫推进驱动的阶段变更"，先问一句这个**。
     */
    public boolean isPlayerSession() {
        return phase == StratagemPhase.INPUTTING || phase == StratagemPhase.READY_TO_THROW;
    }

    /**
     * <b>玩家自己的会话</b>驱动的阶段变更（{@code IDLE} / {@code INPUTTING} /
     * {@code READY_TO_THROW}）。
     * <p>
     * 只有"开始/重开输入会话""输入推进""投出"这几条路径该用它。
     */
    void setPhase(StratagemPhase phase) {
        this.phase = phase;
    }

    /**
     * <b>呼叫推进</b>驱动的阶段变更（{@code BEACON_ACTIVE} / {@code CALLING_IN} /
     * {@code EXECUTING} / {@code COOLDOWN}）。
     * <p>
     * ⚠️⚠️ <b>玩家自己正在输入 / 待投时，它什么都不做。</b>
     * <p>
     * 这是"呼叫推进不会顶掉玩家的输入"这条不变式的**唯一汇聚点**。旧写法是让每个
     * 调用点自己写 {@code if (!state.isPlayerSession())} —— 一共四个调用点，
     * 已经漏过两次（{@code onBeaconLanded} 与 {@code armPayload}）。而
     * {@code armPayload} 是**每一发炮弹落地都会跑**的，漏掉它的后果就是实测反馈的
     * 「放出 380 后又输入了一个轨道精准拿在手里，等 380 炮弹落地再想丢就丢不了了」。
     * <p>
     * 守卫放在这里，比在四个地方各写一遍可靠：**新加一个呼叫阶段时不可能忘。**
     * <p>
     * 反过来说，需要无条件写阶段的地方（例如投出那一刻）用 {@link #setPhase}。
     */
    void setCallPhase(StratagemPhase phase) {
        if (isPlayerSession()) {
            return;
        }
        this.phase = phase;
    }

    public List<StratagemDirection> entered() {
        return List.copyOf(entered);
    }

    public List<StratagemDefinition> candidates() {
        return candidates;
    }

    public ResourceLocation pendingId() {
        return pendingId;
    }

    /** 用于显示的「当前呼叫」：最早创建的那次。没有则 null。 */
    public UUID activeCallId() {
        return activeCallIds.isEmpty() ? null : activeCallIds.iterator().next();
    }

    /** 全部在飞的呼叫（只读）。 */
    public java.util.Set<UUID> activeCallIds() {
        return java.util.Collections.unmodifiableSet(activeCallIds);
    }

    public boolean hasActiveCall(UUID id) {
        return id != null && activeCallIds.contains(id);
    }

    public int activeCallCount() {
        return activeCallIds.size();
    }

    /** 还能不能再开一次（有上限，防止刷）。 */
    public boolean canStartAnotherCall() {
        return activeCallIds.size() < MAX_CONCURRENT_CALLS;
    }

    /** 登记一次新呼叫。超过上限返回 false（调用方应当拒绝这次呼叫）。 */
    boolean addActiveCall(UUID id) {
        if (id == null || activeCallIds.size() >= MAX_CONCURRENT_CALLS) {
            return false;
        }
        return activeCallIds.add(id);
    }

    /** 一次呼叫结束（完成或取消）。 */
    boolean removeActiveCall(UUID id) {
        return id != null && activeCallIds.remove(id);
    }

    /** HUD / 命令里代表这个玩家的战备 id，可能为 null。 */
    public ResourceLocation displayId() {
        return displayId;
    }

    void setDisplayId(ResourceLocation id) {
        this.displayId = id;
    }

    /** 开始一次输入会话。 */
    void beginSession(List<StratagemDefinition> candidates) {
        inputTarget=objectiveTarget;
        this.candidates = List.copyOf(candidates);
        this.entered.clear();
        this.pendingId = null;
        this.phase = StratagemPhase.INPUTTING;
    }

    /** 推进一格输入。 */
    void pushInput(StratagemDirection direction, List<StratagemDefinition> remaining) {
        this.entered.add(direction);
        this.candidates = List.copyOf(remaining);
    }

    /** 输错时按明确策略重置：清空已输入，候选集回到本会话开始时的那批。 */
    void resetInput(List<StratagemDefinition> candidates) {
        this.entered.clear();
        this.candidates = List.copyOf(candidates);
        this.pendingId = null;
        this.phase = StratagemPhase.INPUTTING;
    }

    void markReady(ResourceLocation id) {
        this.pendingId = id;
        this.phase = StratagemPhase.READY_TO_THROW;
    }

    /**
     * 清掉所有"临时"状态：输入会话、待投目标、活动 call 指针。
     * <p>
     * <b>刻意不动冷却与次数。</b> 登出/死亡/换维度清的是"正在进行中的东西"，
     * 不是"已经付过的代价"。是否保留冷却由调用方决定 —— 见
     * {@code StratagemRuntime.forgetPlayer}（那里连冷却一起丢，因为整条玩家记录都要删）。
     */
    void clearTransient() {
        inputTarget=null;
        this.entered.clear();
        this.candidates = List.of();
        this.pendingId = null;
        // ⚠️ **这里不清 activeCallIds。** 那些是独立的在飞呼叫，跟输入会话无关。
        // 旧版在这里把唯一的 activeCallId 清成 null —— 那是在「一次只能有一个呼叫」
        // 的前提下才成立的写法。现在允许多个并存，清了会让在飞的那次从玩家状态里
        // 消失（冷却与阶段都跟着乱）。
        this.displayId = null;
        this.phase = activeCallIds.isEmpty()
                ? StratagemPhase.IDLE : StratagemPhase.CALLING_IN;
    }

    // ------------------------------------------------------------------ 冷却 / 次数

    /**
     * 这个战备现在能不能用。
     * <p>
     * <b>两种冷却模型的闸门不是同一个东西，所以这里要分开判：</b>
     * <ul>
     *   <li>{@code COOLDOWN} —— 次数无限，闸门是"上一次呼叫之后过了多久"；</li>
     *   <li>{@code CHARGES} —— 闸门是"还有没有次数"，{@code cooldownTicks} 变成
     *       "回充一格需要多久"，<b>不再是两次呼叫之间的间隔</b>。</li>
     * </ul>
     * 早先的版本对两种模式都先判冷却，结果是 CHARGES 模式下次数永远掉不到 max-1 以下
     * （回充间隔和呼叫冷却同一个数），次数系统等于不存在。离线自测抓到了这一点。
     *
     * @return {@link StratagemRejectReason#NONE} 表示可用
     */
    public StratagemRejectReason usability(StratagemDefinition def, long now) {
        if (def == null) {
            return StratagemRejectReason.UNKNOWN_STRATAGEM;
        }
        if (!def.enabled()) {
            return StratagemRejectReason.DISABLED;
        }
        if (!equipped.contains(def.id())) {
            return StratagemRejectReason.NOT_EQUIPPED;
        }
        if (def.rechargeMode() == StratagemDefinition.RechargeMode.CHARGES) {
            return chargesOf(def, now) > 0
                    ? StratagemRejectReason.NONE : StratagemRejectReason.NO_CHARGES;
        }
        return remainingCooldown(def, now) > 0
                ? StratagemRejectReason.ON_COOLDOWN : StratagemRejectReason.NONE;
    }

    /**
     * 当前挡着这个战备的剩余 tick 数（HUD 倒计时 / 命令输出用）。
     * <p>
     * {@code COOLDOWN} 模式下是剩余冷却；{@code CHARGES} 模式下是"下一格回充还要多久"
     * （次数已满时是 0）。
     */
    public int remainingGateTicks(StratagemDefinition def, long now) {
        if (def == null) {
            return 0;
        }
        if (def.rechargeMode() == StratagemDefinition.RechargeMode.CHARGES) {
            if (chargesOf(def, now) >= def.maxCharges()) {
                return 0;
            }
            Long next = nextRechargeTick.get(def.id());
            if (next == null) {
                return 0;
            }
            return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, next - now));
        }
        return remainingCooldown(def, now);
    }

    /** Project an authoritative team deadline onto the existing input and display gate. */
    public boolean syncTeamCooldown(StratagemDefinition def, long deadline, long now) {
        if (def.category() != StratagemDefinition.Category.SQUAD || !isEquipped(def.id())) return false;
        long before = cooldownEndTick.getOrDefault(def.id(), 0L);
        long after = deadline <= now ? 0 : deadline;
        if (before == after) return false;
        if (after == 0) cooldownEndTick.remove(def.id());
        else cooldownEndTick.put(def.id(), after);
        return true;
    }

    /** 剩余冷却 tick，0 = 不在冷却。顺带把已经过期的条目摘掉。 */
    public int remainingCooldown(StratagemDefinition def, long now) {
        Long end = cooldownEndTick.get(def.id());
        if (end == null) {
            return 0;
        }
        long remaining = end - now;
        if (remaining <= 0L) {
            cooldownEndTick.remove(def.id());
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, remaining);
    }

    /** 剩余次数。无限次数返回 -1。惰性回充在这里发生。 */
    public int chargesOf(StratagemDefinition def, long now) {
        if (def.unlimitedCharges()) {
            return -1;
        }
        int current = charges.getOrDefault(def.id(), def.maxCharges());
        if (current >= def.maxCharges() || def.cooldownTicks() <= 0) {
            return current;
        }
        Long next = nextRechargeTick.get(def.id());
        if (next == null || now < next) {
            return current;
        }
        // 一次性把"错过了几次回充"补齐，而不是每次 tick 加一 —— 没有 tick 在跑。
        long elapsed = now - next;
        long extra = elapsed / def.cooldownTicks() + 1L;
        int updated = (int) Math.min(def.maxCharges(), current + extra);
        charges.put(def.id(), updated);
        nextRechargeTick.put(def.id(), next + extra * def.cooldownTicks());
        if (updated >= def.maxCharges()) {
            nextRechargeTick.remove(def.id());
        }
        return updated;
    }

    /**
     * 一次呼叫完成后记账。
     * <p>
     * 两种模式记的不是同一笔账（见 {@link #usability}）：
     * <ul>
     *   <li>{@code COOLDOWN} —— 写一个"到某个 tick 之前不许再用"；</li>
     *   <li>{@code CHARGES} —— 扣一格，并把回充计时推后。**不写呼叫冷却**，
     *       所以次数够的时候可以连着叫。</li>
     * </ul>
     */
    void applyCallCost(StratagemDefinition def, long now) {
        if (def.rechargeMode() == StratagemDefinition.RechargeMode.CHARGES) {
            int current = chargesOf(def, now);
            int updated = Math.max(0, current - 1);
            charges.put(def.id(), updated);
            if (updated < def.maxCharges()) {
                // 已经有一格在回充队列里就不动它 —— 否则连着叫三次会把回充推后三次。
                nextRechargeTick.putIfAbsent(def.id(), now + Math.max(1, def.cooldownTicks()));
            }
            return;
        }
        if (def.cooldownTicks() > 0) {
            cooldownEndTick.put(def.id(), now + def.cooldownTicks());
        }
    }

    /**
     * 退还一次呼叫的代价 —— 与 {@link #applyCallCost} **严格互逆**。
     * <p>
     * <b>为什么需要它。</b> 代价记在**投出那一刻**（HD2 里冷却就是从扔出球开始走的），
     * 而 {@code cancel} 的既有设计是"取消不掉冷却"（误投一次不该被罚）。
     * 两个决定凑在一起，就必须有一个明确的退还动作，否则取消一次就等于白扣 80 秒。
     * <p>
     * <b>为什么 CHARGES 要把回充计时也撤掉。</b> {@code applyCallCost} 在扣格的同时
     * {@code putIfAbsent} 了一条回充计时。只还格不撤计时的话，次数补满之后那条计时
     * 还挂在表里 —— 不会多送次数（{@code chargesOf} 在满格时提前返回），
     * 但它是一条**再也不会被读到**的垃圾条目，留着会让"次数为什么对不上"变成一个
     * 需要读三处代码才能回答的问题。补满就摘掉。
     */
    void refundCallCost(StratagemDefinition def, long now) {
        if (def == null) {
            return;
        }
        if (def.rechargeMode() == StratagemDefinition.RechargeMode.CHARGES) {
            int restored = Math.min(def.maxCharges(), chargesOf(def, now) + 1);
            charges.put(def.id(), restored);
            if (restored >= def.maxCharges()) {
                nextRechargeTick.remove(def.id());
            }
            return;
        }
        // COOLDOWN：同一定义不可能有第二次在飞（投出即进冷却，第二次根本叫不出来），
        // 所以直接摘掉不会误伤别人。
        cooldownEndTick.remove(def.id());
    }

    /**
     * 这条记录里还有没有**值得跨重连记住**的东西。
     * <p>
     * 只看两样：**没过期的冷却** 和 **没回满的次数**。输入会话、活动呼叫、
     * displayId 都是临时状态，登出时已经被 {@link #clearTransient()} 清掉了。
     * <p>
     * <b>为什么次数用 {@code nextRechargeTick} 判断而不是逐个比 charges。</b>
     * 这个类不能用 {@code StratagemRegistry}（它是 JDK-only 离线自测的子集，
     * 一旦引用注册表就编译不进那个子集），所以拿不到 {@code maxCharges}。
     * 而 {@code applyCallCost} 与 {@code chargesOf} 对这条计时是**严格对称**的：
     * 只有"扣了之后没满"才 put，补满就 remove。于是
     * <b>表里有条目 ⟺ 有战备没回满</b> —— 不需要 maxCharges 也能判。
     *
     * @param now 当前世界 tick；负值表示拿不到时间
     */
    public boolean hasAnythingToRemember(long now) {
        // 判据**只有一条**：到点没有。
        //
        // ⚠️ 刻意不在这里读 cooldownEndTick / nextRechargeTick：
        // 那些表是**惰性求值**的（读的时候才结算），而本方法是**纯读** ——
        // "已经回满、但计时条目还没被结算掉"这种中间态在这里看不出来，
        // 而离线玩家永远不会触发那次结算，于是那类记录永远清不掉 = 无界增长。
        // 第一版就是这么写错的，被离线自测抓到（见 FINAL REPORT 附录 R.5）。
        //
        // 判据简化成"到点没有"之后，那个坑**结构上不存在了** ——
        // 而不是"靠加一个窗口绕过去"。
        return now >= 0L && now < retainUntilTick;
    }

    /**
     * 登出时记下"保留到哪个 tick"。由 {@code StratagemRuntime.forgetPlayer} 算好。
     * <p>
     * <b>为什么是一个绝对 tick，而不是"登出时刻 + 窗口"每次现算。</b>
     * 现算会随每一次清理往后滑，于是窗口永远不到期、记录永远清不掉 ——
     * 这正是"看起来加了上限、实际没有"的典型写法。
     */
    void markRetained(long untilTick) {
        this.retainUntilTick = untilTick;
    }

    /** 清冷却（{@code /hd2stratagem cooldown reset}）。 */
    public int resetCooldown(ResourceLocation only) {
        if (only == null) {
            int n = cooldownEndTick.size();
            cooldownEndTick.clear();
            return n;
        }
        return cooldownEndTick.remove(only) == null ? 0 : 1;
    }
}
