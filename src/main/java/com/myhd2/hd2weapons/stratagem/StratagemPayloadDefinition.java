package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;

import java.util.Locale;

/**
 * 一个战备载荷的<b>伤害参数</b>。
 * <p>
 * 与 {@link StratagemDefinition} 分开的理由见那边的类注释：呼叫方式与伤害模型是两条
 * 独立的演化轴。同一个 {@code ORBITAL_STRIKE} 载荷将来可以被多个不同的呼叫码复用，
 * 反过来一个呼叫码也可以换载荷而不用改序列。
 * <p>
 * <b>两段伤害是刻意的。</b> HD2 的爆炸武器是"直接命中伤害 + 爆炸伤害"两段，
 * 本项目已有的 AC-8（325 + 150）和 CB-9（270 + 350）就是这么实现的
 * （{@code ImpactExplosionHandler}）。轨道打击沿用同一个模型：
 * <ul>
 *   <li>{@link #directDamage()} —— 只作用于<b>落点正下方那一个</b>实体，半径极小；</li>
 *   <li>{@link #explosionDamage()} —— 作用于整个球体，逐部位结算、按距离衰减。</li>
 * </ul>
 * 两段都通过 {@code BlastEntity} 投递，因此穿甲、爆炸抗性、部位结算、归因全部复用既有管线。
 * <p>
 * <b>全部字段是 POC。</b> 本工作区没有可引用的 HD2 官方"轨道精准打击"伤害表，
 * 因此 {@code data/hd2weapons/stratagem_payloads/orbital_precision.json} 里的数值是
 * 按量级估的占位值，**不得**在报告里写成"官方数值"。见。
 *
 * @param id                   唯一 id
 * @param kind                 载荷类型
 * @param directDamage         直接命中伤害（0 = 不要这一段）
 * @param directRadius         直接命中判定半径（格）
 * @param directPenetration    直接命中穿甲等级（HD2 0..10）
 * @param explosionDamage      爆炸中心伤害（0 = 不要这一段）
 * @param explosionRadius      爆炸外半径（格）
 * @param explosionInnerRadius 爆炸内半径（格，全额伤害区），{@code <= 0} = 未指定
 * @param explosionPenetration 爆炸穿甲等级（HD2 0..10）
 * @param delayTicks           信标落地后<b>额外</b>再等的 tick（弹体飞行时间）
 * @param creditGunId          击杀归因用的合成 id；null = 不回填击杀计数
 * @param source               来源标签（packaged / overlay）
 */
public record StratagemPayloadDefinition(
        ResourceLocation id,
        Kind kind,
        float directDamage,
        float directRadius,
        int directPenetration,
        float explosionDamage,
        float explosionRadius,
        float explosionInnerRadius,
        int explosionPenetration,
        int delayTicks,
        // ---- 弹幕（barrage）参数 ----
        /**
         * 一次呼叫打几发。1 = 单发（Orbital Precision Strike）；
         * 15 = HD2 的 380mm 弹幕。
         */
        int shellCount,
        /** 弹幕散布半径（格）。{@code shellCount > 1} 时，炮弹落在一个 2×spread 见方的网格里。 */
        float barrageSpread,
        /** 相邻两发之间错开多少 tick（**同一波之内**）。 */
        int barrageIntervalTicks,
        /**
         * 弹幕分几波。
         * <p>
         * 1 = 全部一次打完（第一版的做法，实测反馈「380 是有好几轮的」）。
         * 3 = 3 波，每波 {@code shellCount / barrageWaves} 发。
         */
        int barrageWaves,
        /** 两波之间隔多少 tick。 */
        int barrageWaveIntervalTicks,
        // ---- 落点附加效果（都默认关闭）----
        /**
         * 落地时炸掉多少方块（半径，格）。{@code 0} = **不做地形破坏**。
         * <p>
         * ⚠️ 要求"terrain destruction **默认关闭**"，更是明确要求
         * 精准打击**不做**地形破坏。所以默认值是 0，**必须按载荷逐个开**。
         * <p>
         * 上界 {@link #MAX_TERRAIN_RADIUS} 是防呆：配置里手滑写个 20，
         * 挖掉的就是一大片地形，而且**不可逆**。
         */
        float terrainRadius,
        /**
         * 落地时把范围内的活物点燃多少秒。{@code 0} = 不点（普通高爆弹）。
         * <p>
         * 凝固汽油弹的身份就是这个 —— HD2 的数据里它是
         * {@code Fire}(100×3s) + {@code BurningHeavy}(200×1s)，AP4。
         * <p>
         * <b>只点燃活物，不放火方块。</b> 放 {@code Blocks.FIRE} 会真的把森林点着且不可逆，
         * 那是"地形破坏"的另一件事（见 {@code terrainRadius}）。
         */
        float igniteSeconds,
        /**
         * **地火在地面上烧多久**（秒）。{@code 0} = 沿用 {@link #igniteSeconds}。
         * <p>
         * <b>为什么和 {@link #igniteSeconds} 分开。</b> 那是"一个活物被点着之后烧多久"
         * （HD2：{@code Fire} 3s + {@code BurningHeavy} 1s = 4s），而这是
         * "那片地还在烧多久" —— 在 HD2 里两者明显不同：**弹幕结束后地面还会继续烧一段时间**。
         * <p>
         * ⚠️ <b>HD2 没有记载这个值。</b> 查过 wiki.gg（中/英文 Orbital_Napalm_Barrage
         * 与 Status_Effects）、Fandom、Training Manual：只有状态时长，没有"地面火场存留多久"。
         * wiki 的战术段只说 "long duration and lasting flames"、火池会超出 25m 轰炸区。
         * 所以凝固汽油弹取 **10 秒**（INFERENCE），改这个字段即可调整。
         */
        float groundFireSeconds,
        /**
         * 站在火里**每秒结算一次**的伤害。{@code 0} = 只有火的表现、没有火的伤害。
         * <p>
         * HD2：{@code Fire} 100 + {@code BurningHeavy} 200 = **300**（两者标准伤害与
         * 耐久伤害相同）。详见 {@link #igniteSeconds}。
         */
        float fireDamage,
        /**
         * 火伤害的穿甲等级。HD2 的 {@code Fire} / {@code BurningHeavy} 都是
         * {@code Heavy = AP4}。
         * <p>
         * ⚠️ <b>它不是装饰。</b> 这个值要靠 {@code BlastEntity} 才能进 HD2 的护甲管线
         * （见 {@code StratagemGroundFire} 的注释），所以火伤害是**带穿甲**的 ——
         * 打 AV3 以上的部位会被减伤，而不是无脑穿透。
         */
        int firePenetration,
        /** Demolition force at blast centre (defaults to 30, same as BlastEntity.DEFAULT_DEMOLITION_FORCE). */
        int demolitionForce,
        /** True = keep full demolitionForce across the entire explosionRadius with zero outer falloff. */
        boolean fullRadiusDemolition,
        ResourceLocation creditGunId,
        String source) {

    public static final int DEFAULT_DEMOLITION_FORCE = 30;
    public static final int MAX_DEMOLITION_FORCE = 100;

    /** Backwards-compatible 22-arg constructor for existing tests/callers. */
    public StratagemPayloadDefinition(
            ResourceLocation id, Kind kind,
            float directDamage, float directRadius, int directPenetration,
            float explosionDamage, float explosionRadius, float explosionInnerRadius, int explosionPenetration,
            int delayTicks,
            int shellCount, float barrageSpread, int barrageIntervalTicks, int barrageWaves, int barrageWaveIntervalTicks,
            float terrainRadius, float igniteSeconds, float groundFireSeconds, float fireDamage, int firePenetration,
            ResourceLocation creditGunId, String source) {
        this(id, kind, directDamage, directRadius, directPenetration,
                explosionDamage, explosionRadius, explosionInnerRadius, explosionPenetration,
                delayTicks, shellCount, barrageSpread, barrageIntervalTicks, barrageWaves, barrageWaveIntervalTicks,
                terrainRadius, igniteSeconds, groundFireSeconds, fireDamage, firePenetration,
                DEFAULT_DEMOLITION_FORCE, false, creditGunId, source);
    }

    /** 直接命中段的最小/最大半径。上界防的是"把直接伤害变成第二个大爆炸"。 */
    public static final float MIN_DIRECT_RADIUS = 0.25F;
    public static final float MAX_DIRECT_RADIUS = 3.0F;

    /** 爆炸外半径上界。比 HD2 现有最大爆炸（500 格那类脚本爆炸不算）宽裕得多。 */
    public static final float MAX_EXPLOSION_RADIUS = 64.0F;

    /** 额外延迟上界：10 秒。 */
    public static final int MAX_DELAY_TICKS = 20 * 10;

    /** 弹幕最多几发。15 是 HD2 的 380mm；给到 32 是留余量，再多就该怀疑数据了。 */
    public static final int MAX_SHELL_COUNT = 32;
    /** 散布半径上限（格）。 */
    public static final float MAX_BARRAGE_SPREAD = 64.0F;
    /** 相邻两发的最大间隔（tick）。 */
    public static final int MAX_BARRAGE_INTERVAL = 40;
    /** 弹幕最多分几波。 */
    public static final int MAX_BARRAGE_WAVES = 8;
    /** 波与波之间最长隔多少 tick。 */
    public static final int MAX_WAVE_INTERVAL = 200;

    /**
     * 地形破坏半径上限（格）。**防呆**：这个数字是"不可逆地挖掉多少地形"，
     * 配置里手滑多写一个 0 就是灾难。解析期夹住，校验期再拦一次。
     */
    public static final float MAX_TERRAIN_RADIUS = 6.0F;
    /** 点燃时长上限（秒）。 */
    public static final float MAX_IGNITE_SECONDS = 30.0F;
    /** 火伤害上限（每秒一次）。防配置写大 —— 这一项会持续结算，写错就是秒杀。 */
    public static final float MAX_FIRE_DAMAGE = 5000.0F;

    /**
     * 载荷类型。
     * <p>
     * 已实现的是 {@code ORBITAL_STRIKE} / {@code ORBITAL_BARRAGE}（同一套炮弹管线，只差发数）
     * 与 {@code UTILITY}；{@code EAGLE_*} / {@code SENTRY_*} / {@code SUPPLY_DROP} 是预留的合法值。
     */
    public enum Kind {
        ORBITAL_STRIKE,
        /** 多发弹幕（380mm HE Barrage）。与单发打击的区别只有 shellCount。 */
        ORBITAL_BARRAGE,
        EAGLE_STRAFE,
        SENTRY_TURRET,
        SUPPLY_DROP,
        /**
         * <b>刻意没有任何伤害的载荷</b> —— 它的"效果"整个由别的模块提供。
         * <p>
         * <b>为什么需要它。</b> 校验器有一条铁律：一个既没有直接段也没有爆炸段的载荷
         * 是数据错误（"这个载荷不会造成任何效果"）。但有一类战备本来就**不该**炸任何东西 ——
         * HD2 的"上传数据"就是：它在终端上开始一次上传，伤害表里一个数字都用不上。
         * 没有这个 kind 的话，只能给它配一个 1 点伤害的假爆炸来骗过校验器 ——
         * 而那个假爆炸会真的在呼叫者脚下响。
         * <p>
         * <b>所以它的规则是反过来的一条</b>（见 {@code StratagemValidator}）：
         * {@code UTILITY} 载荷<b>必须</b>完全无效果 —— 配了伤害 / 地形破坏 / 燃烧就是错误，
         * 而不是"允许"。同时 {@code UTILITY} 只对
         * {@link StratagemDefinition.TargetingMode#SELF} 有意义：
         * 投出信标却什么都不炸，是纯粹的无效数据。
         */
        UTILITY;

        public static Kind parse(String raw) {
            if (raw == null) {
                return ORBITAL_STRIKE;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    public StratagemPayloadDefinition {
        source = source == null ? "unknown" : source;
    }

    /** 有没有直接命中段。 */
    /** 是不是弹幕（多发）。 */
    public boolean isBarrage() {
        return shellCount > 1;
    }

    public boolean hasDirect() {
        return directDamage > 0.0F;
    }

    /** 有没有爆炸段。 */
    public boolean hasExplosion() {
        return explosionDamage > 0.0F && explosionRadius > 0.0F;
    }

    /** 会不会在落点炸掉方块。 */
    public boolean breaksTerrain() {
        return terrainRadius > 0.0F;
    }

    /** 会不会在落点点燃活物（凝固汽油弹）。 */
    public boolean isIncendiary() {
        return igniteSeconds > 0.0F;
    }

    /** 火会不会**造成伤害**（不只是表现）。 */
    public boolean fireHurts() {
        return isIncendiary() && fireDamage > 0.0F;
    }

    /** 地火实际烧多久（秒）。没配就沿用"点燃活物的时长"，保证已有数据不用改。 */
    public float effectiveGroundFireSeconds() {
        return groundFireSeconds > 0.0F ? groundFireSeconds : igniteSeconds;
    }

    /**
     * 实际生效的内半径。
     * <p>
     * {@code <= 0} 表示"未指定"，回落外半径的一半 —— 与
     * {@code BlastEntity.innerRadius()} 的回落规则一致，避免两边各写一套默认值。
     */
    public float effectiveInnerRadius() {
        if (explosionInnerRadius > 0.0F) {
            return Math.min(explosionInnerRadius, explosionRadius);
        }
        return explosionRadius * 0.5F;
    }

    /** 直接命中段的有效半径（未配置时给一个贴身的小半径）。 */
    public float effectiveDirectRadius() {
        return directRadius > 0.0F ? directRadius : 1.0F;
    }

    @Override
    public String toString() {
        return id + "[" + kind + ", direct=" + directDamage + "@" + effectiveDirectRadius()
                + " AP" + directPenetration
                + ", blast=" + explosionDamage + "@" + explosionRadius
                + "(inner " + effectiveInnerRadius() + ", AP " + explosionPenetration + ")"
                + ", delay=" + delayTicks
                + (terrainRadius > 0.0F ? ", crater r=" + terrainRadius : "")
                + (igniteSeconds > 0.0F ? ", ignite " + igniteSeconds + "s" : "")
                + (isIncendiary() ? "/ground " + effectiveGroundFireSeconds() + "s" : "")
                + (fireHurts() ? " @" + fireDamage + "/s AP" + firePenetration : "")
                + "]";
    }
}
