package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.Event;

import java.util.UUID;

/**
 * <b>「有人在**自己脚下**放了一个战备」</b> —— 由 {@link StratagemService} 在一次
 * {@link StratagemDefinition.TargetingMode#SELF} 呼叫生效的那一刻发到 NeoForge 游戏总线上。
 * <p>
 * <b>为什么需要它（而不是让 HD2Weapons 直接去调用目标系统）。</b>
 * 依赖方向是单向的：{@code HD2Objectives} → {@code HD2Enemies} → {@code HD2Weapons} → TaCZ
 * （见 §2.1）。HD2Objectives 已经 compileOnly 了 HD2Weapons 的 jar，
 * 反过来的依赖会直接构成环。所以这里只广播一个**事实**，谁关心谁自己订阅 ——
 * HD2Weapons 因此**完全不知道**"目标""终端""上传"这些概念的存在，
 * 它只知道"这个战备在呼叫者脚下生效了"。
 * <p>
 * <b>⚠️ 这是一个请求，不是授权。</b>
 * 事件本身<b>不携带任何裁决</b>：没有"接受/拒绝"的返回值（{@link #setResult} 刻意不用），
 * 因为投递方（HD2Objectives）必须**自己重新校验一切** —— 世界、半径、状态、存活、
 * 动作合法性（的那十一条）。订阅方拿到它之后能做的只有"按自己的规则再查一遍"，
 * 查不过就当没发生过。<b>在大厅里按出这个码，必须什么都不改变。</b>
 * <p>
 * <b>⚠️ 载荷里没有"是哪个目标"。</b>
 * 身份只有四样：谁（{@link #playerId()}）、什么战备（{@link #stratagemId()}）、
 * 在哪个世界、在哪个坐标。要落到"哪一个目标"上，是订阅方按<b>它自己的</b>半径规则
 * 从自己的目标表里解出来的 —— 这正是"HD2Weapons 不知道目标是什么"的含义。
 * <p>
 * <b>⚠️ 不要长期持有 {@link #player()}。</b>
 * 事件对象是**当次派发的临时对象**（服务端主线程，同步调用，投递完就没人引用）。
 * 订阅方要留存只能留 {@link #playerId()} / {@link #dimensionKey()} / 坐标 ——
 * 这与 §3.4「不长期保存 Entity / World / ServerPlayer 强引用」一致。
 * <p>
 * <b>⚠️ ONE CLOCK。</b> {@link #gameTick()} 是 {@link StratagemRuntime#now()}
 * （服务端主世界 tick），不是发出事件那个维度的钟。用途是限流/去重这类跨维度的比较 ——
 * 任何"可能和别处写下的 deadline 相比"的时间都必须来自同一个钟，
 * 否则会重演任务世界里"刚投出去就被判超时"那个 bug（见 {@code StratagemRuntime.now()}）。
 */
public final class StratagemSelfCallEvent extends Event {

    private final ServerPlayer player;
    private final ResourceLocation stratagemId;
    private final String dimensionKey;
    private final double x;
    private final double y;
    private final double z;
    private final long gameTick;
    private final String objectiveTarget;
    public String objectiveTarget(){return objectiveTarget;}

    /**
     * @param player       呼叫者（当次派发有效，**不要留存**）
     * @param stratagemId  生效的战备 id —— 订阅方按它判断"这个请求跟不跟我有关"
     * @param dimensionKey 生效时所在维度（{@code level.dimension().location().toString()}）
     * @param x            SELF 生效点：呼叫者脚下
     * @param y            SELF 生效点：呼叫者脚下
     * @param z            SELF 生效点：呼叫者脚下
     * @param gameTick     {@link StratagemRuntime#now()}；负值 = 拿不到时间
     */
    public StratagemSelfCallEvent(ServerPlayer player, ResourceLocation stratagemId,
                                  String dimensionKey, double x, double y, double z,
                                  long gameTick) {
        this(player,stratagemId,dimensionKey,x,y,z,gameTick,null);
    }
    public StratagemSelfCallEvent(ServerPlayer player, ResourceLocation stratagemId, String dimensionKey,
                                  double x,double y,double z,long gameTick,String objectiveTarget) {
        this.objectiveTarget=objectiveTarget;
        this.player = player;
        this.stratagemId = stratagemId;
        this.dimensionKey = dimensionKey == null ? "" : dimensionKey;
        this.x = x;
        this.y = y;
        this.z = z;
        this.gameTick = gameTick;
    }

    /** 呼叫者。**只在本次派发内使用**，不要存进任何长期结构。 */
    public ServerPlayer player() {
        return player;
    }

    /** 呼叫者的 id。要留存就留这个。 */
    public UUID playerId() {
        return player == null ? null : player.getUUID();
    }

    /** 生效的战备 id。订阅方靠它决定"这跟我有没有关系"。 */
    public ResourceLocation stratagemId() {
        return stratagemId;
    }

    /** 生效时所在维度的稳定键（与 {@code ServerLevel.dimension().location()} 同形）。 */
    public String dimensionKey() {
        return dimensionKey;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    /** {@link StratagemRuntime#now()} 的读数；负值表示拿不到时间。 */
    public long gameTick() {
        return gameTick;
    }

    /** 一行日志用的描述。 */
    public String describe() {
        return (stratagemId == null ? "?" : stratagemId.toString())
                + " by " + (player == null ? "?" : player.getName().getString())
                + " at " + String.format(java.util.Locale.ROOT, "%.2f/%.2f/%.2f", x, y, z)
                + " in " + dimensionKey;
    }
}
