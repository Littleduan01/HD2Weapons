package com.myhd2.hd2weapons.combat;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.Event;

/**
 * <b>「HD2 的一次爆炸真的响了」</b> —— 由 {@code BlastEntity#detonate()} 在伤害结算之前
 * 发到 NeoForge 游戏总线上，携带这次爆炸的<b>真实数值</b>（中心、半径、伤害、
 * <b>拆毁值 demolitionForce</b>）。
 *
 * <p><b>为什么需要它（而不是让 HD2Objectives 去听原版的 {@code ExplosionEvent}）。</b>
 * 原版那条路在本项目里是<b>死的</b>：HD2 的爆炸武器<b>从不调用 {@code Level#explode}</b>
 * —— 见 {@link BlastEntity} 的类注释，HD2 的伤害是绝对值（AC-8 的爆炸 150、CB-9 的 350），
 * 表达不成一个原版半径，所以 {@code detonate()} 是<b>直接对每个受害者</b>
 * {@code victim.hurt(...)}。后果是：<b>一次 HD2 爆炸根本不会产生原版的
 * {@code ExplosionEvent.Detonate}</b>，订阅它的代码永远看不到真正的武器数值。
 * 于是「虫巢该不该被这一发炸开」这个问题，在事件层就<b>没有答案</b>，
 * 不管订阅方多聪明。
 *
 * <p><b>为什么是事件，而不是直接调用。</b> 依赖方向是单向的（ §2.1）：
 * {@code HD2Objectives} → {@code HD2Enemies} → {@code HD2Weapons} → TaCZ。
 * HD2Objectives 已经 compileOnly 了 HD2Weapons 的 jar，反过来的依赖会直接构成环。
 * 所以 HD2Weapons 只广播一个<b>事实</b>：谁关心谁自己订阅。它因此<b>完全不知道</b>
 * 「虫巢」「洞口」「外壳」这些概念的存在 —— 这正是与
 * {@code StratagemSelfCallEvent}（战备在呼叫者脚下生效）同一套做法。
 *
 * <p><b>⚠️ 这是一个事实，不是一次裁决。</b> 事件里没有「接受 / 拒绝」的返回值。
 * 拆毁判定（两个阈值 20 / 40、线性衰减、洞口半径、每口洞独立判）<b>全部留在订阅方</b>，
 * 因为它才是那条规则的唯一实现处。本事件只负责把「这一发能拆多少」如实带出去 ——
 * 在此之前，那个数字<b>从来没有离开过 HD2Weapons</b>。
 *
 * <p><b>⚠️ 不要长期持有 {@link #level()}。</b> 事件对象是当次派发的临时对象
 * （服务端主线程，同步调用，投递完就没人引用）。要留存只能留
 * {@link #dimensionKey()} 与坐标 —— 与 §3.4
 * 「不长期保存 Entity / World / Chunk / ServerPlayer 强引用」一致。
 *
 * <p><b>⚠️ 一次打击可能连发两次。</b> 战备的轨道打击是「贴身直接命中 + 主爆炸」两段
 * （{@link BlastEntity} 的 {@code quiet} 字段），两段<b>同 tick、同中心</b>各自引爆一次，
 * 因此本事件会响<b>两次</b>。订阅方如果做的是「每个节点每次爆炸结算一次」的账，
 * 必须先按 ({@link #x()}, {@link #y()}, {@link #z()}, {@link #gameTick()}) 去重，
 * 或者跳过 {@link #silent()} 的那一段 —— 否则同一发炮弹会把同一口洞打两次。
 * 武器路径没有这个问题：它只引爆一段。
 */
public final class HD2BlastEvent extends Event {

    private final ServerLevel level;
    private final String dimensionKey;
    private final Vec3 centre;
    private final float radius;
    private final float damage;
    private final int demolitionForce;
    private final long gameTick;
    private final boolean silent;
    private final boolean fullRadiusDemolition;
    private final KillCredit credit;

    public HD2BlastEvent(ServerLevel level, Vec3 centre, float radius, float damage,
                         int demolitionForce, long gameTick, boolean silent,
                         KillCredit credit) {
        this(level, centre, radius, damage, demolitionForce, gameTick, silent, false, credit);
    }

    public HD2BlastEvent(ServerLevel level, Vec3 centre, float radius, float damage,
                         int demolitionForce, long gameTick, boolean silent,
                         boolean fullRadiusDemolition, KillCredit credit) {
        this.level = level;
        this.dimensionKey = level == null ? "" : level.dimension().location().toString();
        this.centre = centre == null ? Vec3.ZERO : centre;
        this.radius = radius;
        this.damage = damage;
        this.demolitionForce = demolitionForce;
        this.gameTick = gameTick;
        this.silent = silent;
        this.fullRadiusDemolition = fullRadiusDemolition;
        this.credit = credit == null ? KillCredit.NONE : credit;
    }

    /** 爆炸所在的维度。**只在本次派发内使用**，不要存进任何长期结构。 */
    public ServerLevel level() {
        return level;
    }

    /** 维度的稳定键（与 {@code ServerLevel.dimension().location()} 同形）。要留存就留这个。 */
    public String dimensionKey() {
        return dimensionKey;
    }

    /** 爆炸中心。 */
    public Vec3 centre() {
        return centre;
    }

    public double x() {
        return centre.x;
    }

    public double y() {
        return centre.y;
    }

    public double z() {
        return centre.z;
    }

    /**
     * 爆炸半径（格）。
     *
     * <p><b>⚠️ 传给 {@code NestComponent.damageNodes(..., power, ...)} 的就是这个数，不是
     * {@link #damage()}。</b> 那个方法的形参叫 {@code power}，读起来像「威力」，实际收的是
     * <b>半径</b>（原版桥接传的是 {@code Explosion#radius()}）。名字对不上，传错不会报错，
     * 只会让虫巢的触达半径变成一个错误的值 —— 所以这里单独写一句。
     */
    public float radius() {
        return radius;
    }

    /** 爆炸中心的 HD2 伤害（未按距离衰减）。拆毁判定<b>不用</b>这个数，它只是上下文。 */
    public float damage() {
        return damage;
    }

    /**
     * 拆毁值（HD2 wiki 的 Demolition Force），爆炸中心处的值。
     *
     * <p>判定规则<b>不在</b>这里：距离衰减之后够不够 20 / 40，由订阅方按自己的规则算。
     */
    public int demolitionForce() {
        return demolitionForce;
    }

    /** 发出事件那个维度自己的钟（{@code level.getGameTime()}）。去重 / 限流用。 */
    public long gameTick() {
        return gameTick;
    }

    /** true = 两段打击里「不播视觉与音效」的直接命中段。见类注释的去重警告。 */
    public boolean silent() {
        return silent;
    }

    /** true = 整个爆炸半径内拆毁值不衰减（全半径保留中心 demolitionForce）。 */
    public boolean fullRadiusDemolition() {
        return fullRadiusDemolition;
    }

    /** 击杀归因；未归因时是 {@link KillCredit#NONE}，不是 null。 */
    public KillCredit credit() {
        return credit;
    }

    /** 一行日志用的描述。 */
    public String describe() {
        return "dmg=" + damage + " r=" + radius + " demo=" + demolitionForce
                + (silent ? " (direct-hit segment)" : "")
                + " at " + String.format(java.util.Locale.ROOT, "%.2f/%.2f/%.2f",
                        centre.x, centre.y, centre.z)
                + " in " + dimensionKey + " tick=" + gameTick;
    }
}
