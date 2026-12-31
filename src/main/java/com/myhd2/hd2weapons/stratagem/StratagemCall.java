package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.UUID;

/**
 * 一次战备呼叫。
 * <p>
 * <b>为什么定义对象是 final 字段而不是 id。</b> 要求"已经 active 的 call 使用创建时
 * immutable snapshot"。把 {@link StratagemDefinition} 与 {@link StratagemPayloadDefinition}
 * 的对象本身抓住，reload 之后这次呼叫仍然按老数值走完，不会出现"信标是按老 call-in 时间扔的，
 * 爆炸却按新半径算"。
 * <p>
 * <b>不持有 {@code ServerPlayer} / {@code ServerLevel}。</b> 只存 UUID 与
 * {@link ResourceKey}（的运行时安全纪律）。要拿玩家或世界就现查，
 * 查不到就当作"已经没了"处理。
 * <p>
 * <b>单次执行的守卫是 {@link #executed()}。</b> 信标实体每一 tick 都会问"该炸了吗"，
 * 而 {@link #executeAtTick()} 是一个时间点而不是一个窗口，所以必须有一步是幂等的。
 * 另外 {@code StratagemRuntime} 里按 {@link #callInstanceId()} 索引，
 * 同一个 id 的第二次执行请求根本查不到 call。
 */
public final class StratagemCall {

    private final UUID callInstanceId;
    private String objectiveTarget;
    void bindObjective(String target) { objectiveTarget=target; }
    public String objectiveTarget() { return objectiveTarget; }
    /** Player UUID for a normal call, or destroyer UUID for an automatic mission shell. */
    private final UUID ownerId;
    private final StratagemDefinition definition;
    private final StratagemPayloadDefinition payload;
    private final ResourceKey<Level> levelKey;
    private final long createdTick;
    private final boolean playerOwned;

    /** 信标实体的 entity id，{@code -1} = 还没生成。 */
    private int beaconEntityId = -1;
    /**
     * 轨道炮弹实体的 entity id，{@code -1} = 还没打出去。
     * <p>
     * 载荷执行现在由**炮弹命中**触发，不再是"信标原地到点爆炸"。所以一次呼叫要盯两个实体：
     * 信标负责落点与提示，炮弹负责真正的打击。两者任何一个在职责完成前消失，
     * 这次呼叫都要被收掉（见 {@code StratagemRuntime.tick}）。
     */
    private int shellEntityId = -1;
    /** 信标是否已落地。 */
    private boolean landed;
    /** 落地那一刻的游戏 tick。 */
    private long landedTick = -1L;
    /** 载荷应当执行的游戏 tick。落地前无意义。 */
    private long executeAtTick = -1L;
    /** 服务端实际信标落点。UTILITY resolve 必须用它，不能重新信任客户端目标。 */
    private double landingX = Double.NaN;
    private double landingY = Double.NaN;
    private double landingZ = Double.NaN;
    /** 载荷是否已经执行过。**单次执行的唯一守卫。** */
    private boolean executed;

    /**
     * 还有几发没落地。
     * <p>
     * <b>为什么需要它。</b> 单发打击里「一发落地 = 这次呼叫结束」；
     * 但弹幕要等**最后一发**落地才算完 —— 否则第一发就把 call 从活动表里摘了，
     * 后面 14 发全成了「查不到呼叫」的孤儿。
     */
    private int pendingShells;
    private int directImpactEntityId = -1;
    private int blastImpactEntityId = -1;

    /** 弹幕最后一发预计落地的游戏 tick。第一发落地之后 HUD 靠它算"还剩多久"。 */
    private long barrageEndTick = -1L;

    /**
     * 这次呼叫发射过的**全部**炮弹 id。
     * <p>
     * <b>为什么不能只记第一发。</b> 运行时的「炮弹不见了就收掉呼叫」判定原来只看
     * {@link #shellEntityId}（第一发）—— 弹幕第一发一落地，判定立刻命中，
     * 整个呼叫被取消，后面 14 发全部变成孤儿（不引爆、不计冷却）。
     * 实测反馈的「只有第一枚有爆炸特效」「一直 0cd」都是这一个原因。
     */
    private final java.util.List<Integer> shellIds = new java.util.ArrayList<>();

    StratagemCall(UUID callInstanceId, UUID ownerId, StratagemDefinition definition,
                  StratagemPayloadDefinition payload, ResourceKey<Level> levelKey,
                  long createdTick) {
        this(callInstanceId, ownerId, definition, payload, levelKey, createdTick, true);
    }

    StratagemCall(UUID callInstanceId, UUID ownerId, StratagemDefinition definition,
                  StratagemPayloadDefinition payload, ResourceKey<Level> levelKey,
                  long createdTick, boolean playerOwned) {
        this.callInstanceId = callInstanceId;
        this.ownerId = ownerId;
        this.definition = definition;
        this.payload = payload;
        this.levelKey = levelKey;
        this.createdTick = createdTick;
        this.playerOwned = playerOwned;
    }

    public UUID callInstanceId() {
        return callInstanceId;
    }

    public UUID ownerId() {
        return ownerId;
    }

    /** 呼叫发起时的定义快照。 */
    public StratagemDefinition definition() {
        return definition;
    }

    /** 呼叫发起时的载荷快照。 */
    public StratagemPayloadDefinition payload() {
        return payload;
    }

    public ResourceKey<Level> levelKey() {
        return levelKey;
    }

    public long createdTick() {
        return createdTick;
    }

    public boolean playerOwned() {
        return playerOwned;
    }

    public int beaconEntityId() {
        return beaconEntityId;
    }

    void setBeaconEntityId(int id) {
        this.beaconEntityId = id;
    }

    public int shellEntityId() {
        return shellEntityId;
    }

    void setShellEntityId(int id) {
        this.shellEntityId = id;
    }

    public boolean landed() {
        return landed;
    }

    public long landedTick() {
        return landedTick;
    }

    public long executeAtTick() {
        return executeAtTick;
    }

    public double landingX() { return landingX; }
    public double landingY() { return landingY; }
    public double landingZ() { return landingZ; }

    /** 记一发已发射的炮弹。 */
    void addShellId(int id) {
        if (shellIds.size() < StratagemPayloadDefinition.MAX_SHELL_COUNT) {
            shellIds.add(id);
        }
    }

    /**
     * 这次呼叫发射过的全部炮弹 id（只读）。
     * <p>
     * <b>为什么不在这里直接判「还有没有活的」。</b> {@code StratagemCall} 属于离线自测的
     * JDK-only 子集（见 {@code tools/sim_stratagem.py}）—— 一旦出现
     * {@code ServerLevel} 这种 Minecraft 类型，那个子集就编译不过了。
     * 所以这里只交出 id 列表，查世界由 {@code StratagemRuntime} 负责。
     * （同一取舍在"战备球簿记"上已经做过一次。）
     */
    public java.util.List<Integer> shellIds() {
        return java.util.Collections.unmodifiableList(shellIds);
    }

    public long barrageEndTick() {
        return barrageEndTick;
    }

    void setBarrageEndTick(long tick) {
        this.barrageEndTick = tick;
    }

    public int pendingShells() {
        return pendingShells;
    }

    void setImpactEntityIds(int direct, int blast) {
        directImpactEntityId = direct;
        blastImpactEntityId = blast;
    }

    int directImpactEntityId() {
        return directImpactEntityId;
    }

    int blastImpactEntityId() {
        return blastImpactEntityId;
    }

    /** 发射时写入：这次呼叫总共几发。 */
    void setPendingShells(int count) {
        this.pendingShells = Math.max(0, count);
    }

    /** 一发落地。
     *
     * @return 还剩几发（0 = 这是最后一发）
     */
    int countDownShell() {
        return pendingShells > 0 ? --pendingShells : 0;
    }

    public boolean executed() {
        return executed;
    }

    /**
     * 记录信标落地，并算出载荷执行时刻。
     * <p>
     * 执行时刻 = 落地 tick + 定义的 call-in 延迟 + 载荷自己的额外延迟。
     * 三段分开存（{@code landedTick} / {@code executeAtTick}）是的明确要求：
     * "不能输入完成直接爆炸"，而且每一段都要能单独回答"现在走到哪一步了"。
     * <p>
     * 重复落地（同一个信标被两次判定撞地）不会重算时间 —— 只认第一次。
     *
     * @return 是否这一次调用真的改变了状态
     */
    boolean markLanded(long now) {
        return markLanded(now, Double.NaN, Double.NaN, Double.NaN);
    }

    boolean markLanded(long now, double x, double y, double z) {
        if (landed) {
            return false;
        }
        this.landed = true;
        this.landedTick = now;
        this.executeAtTick = now
                + Math.max(0, definition.callInTicks())
                + Math.max(0, payload.delayTicks());
        this.landingX = x;
        this.landingY = y;
        this.landingZ = z;
        return true;
    }

    /** 载荷执行时刻是否已到。 */
    boolean due(long now) {
        return landed && !executed && executeAtTick >= 0L && now >= executeAtTick;
    }

    /**
     * 抢占本次执行权。
     *
     * @return {@code true} 表示调用者拿到了执行权，必须执行；{@code false} 表示已经执行过了
     */
    boolean claimExecution() {
        if (executed) {
            return false;
        }
        executed = true;
        return true;
    }
}
