package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;

/**
 * 一个战备的<b>呼叫参数</b>。
 * <p>
 * <b>为什么不把伤害数值也塞进来。</b> 要求"呼叫参数和伤害参数分开"。
 * 一个 Orbital / Eagle / Sentry 的伤害模型完全不同（轨道是一发爆炸，Eagle 是多次扫射，
 * Sentry 是持续输出），如果都塞进这一张表，未来每加一类战备就要在这张表上加一组
 * 只对那一类有意义的字段，而其余字段全部变成"没用到但必须填"。所以这里只留
 * "怎么呼叫"，"打到什么"交给 {@link StratagemPayloadDefinition}，两边用 {@link #payloadId()} 相连。
 * <p>
 * <b>不可变。</b> 定义一旦加载就冻结：{@link #inputSequence()} 是 {@code List.copyOf}，
 * 所有字段是 final。已经 active 的 call 持有的是创建那一刻的这份对象，
 * 因此 reload 不会让一次进行中的呼叫"半新半旧"。
 *
 * @param id              唯一 id，例如 {@code hd2weapons:orbital_precision_strike}
 * @param displayName     显示名（HUD / 命令用），可以为空
 * @param category        分类，用于命令分组与未来的菜单
 * @param inputSequence   方向序列，非空，长度 1..{@link #MAX_SEQUENCE_LENGTH}
 * @param callInTicks     信标落地到载荷执行的延迟（tick）
 * @param cooldownTicks   一次呼叫后的冷却（tick）
 * @param maxCharges      可用次数，{@code -1} = 无限（只受冷却限制）
 * @param rechargeMode    冷却模型，见 {@link RechargeMode}
 * @param targetingMode   目标获取方式，见 {@link TargetingMode}
 * @param payloadId       指向 {@link StratagemPayloadDefinition} 的 id
 * @param enabled         是否允许呼叫
 * @param defaultEquipped 默认 loadout 是否包含它（§22 的"默认 loadout"）
 * @param source          来源标签（packaged / overlay），只用于日志与命令输出
 */
public record StratagemDefinition(
        ResourceLocation id,
        String displayName,
        Category category,
        List<StratagemDirection> inputSequence,
        int callInTicks,
        int cooldownTicks,
        int maxCharges,
        RechargeMode rechargeMode,
        TargetingMode targetingMode,
        ResourceLocation payloadId,
        boolean enabled,
        boolean defaultEquipped,
        String source) {

    /** 序列长度上界。8 步足够 HD2 里最长的战备码，同时让网络字段天然有界。 */
    public static final int MAX_SEQUENCE_LENGTH = 8;

    /** call-in 延迟上界：60 秒。超过这个值的"战备"不是战备，是定时器。 */
    public static final int MAX_CALL_IN_TICKS = 20 * 60;

    /** 冷却上界：1 小时。 */
    public static final int MAX_COOLDOWN_TICKS = 20 * 3600;

    /** 次数上界。 */
    public static final int MAX_CHARGES = 64;

    /**
     * 战备分类。
     * <p>
     * 只用于命令分组与未来的菜单 —— <b>没有任何逻辑分支读它</b>
     * （改这个值不会改变任何玩法行为）。
     */
    public enum Category {
        ORBITAL,
        EAGLE,
        SENTRY,
        SUPPORT,
        BACKPACK,
        /** Shared mission action, offered through mission availability, not a personal slot. */
        SQUAD,
        /**
         * <b>任务战备（Mission Stratagem）</b> —— HD2 里 {@code stratagem_type = Objective}
         * 的那一类：它不在常规战备清单里，只有在**目标旁边**才会出现。
         * <p>
         * SELF starts a transfer. THROWN_BEACON delivers a bound UTILITY module.
         * Neither is a personal slot. The objective owner controls availability.
         */
        OBJECTIVE;

        public static Category parse(String raw) {
            if (raw == null) {
                return ORBITAL;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /**
     * 目标获取方式。
     * <p>
     * <b>已实现的是 {@link #THROWN_BEACON} 与 {@link #SELF}。</b>
     * {@link #LASER_LOCK} 仍是 schema 上预留的合法值（未实现）。
     */
    public enum TargetingMode {
        /** 玩家投出信标，服务端决定落点。 */
        THROWN_BEACON,
        /**
         * <b>在呼叫者脚下直接生效，不投信标。</b>
         * <p>
         * 序列走完的那一刻就结算，因此：
         * <ul>
         *   <li><b>不发战备球、不进主手</b> —— 没有"第二次按键"，也就不存在投不出去这一说；</li>
         *   <li><b>没有信标实体、没有弹道、没有 call-in 延迟</b> ——
         *       {@link StratagemDefinition#callInTicks()} 与载荷的弹幕参数对 SELF 无意义
         *       （校验器不拦它们，因为"填了也没用"不等于"数据写错了"）；</li>
         *   <li>代价（冷却 / 次数）记在**生效那一刻**，与投出记在投出那一刻同一个道理；</li>
         *   <li>不占并发名额 —— 它是瞬时的，没有"在飞"这个状态；</li>
         *   <li>若载荷有实际效果（非 {@code UTILITY}），会在脚下**打一次**
         *       （复用 {@code BlastEntity} 管线，所以穿甲 / 部位结算 / 归因都是既有那一套）。
         *       ⚠️ 也就是说一个有伤害的 SELF 载荷就是**在自己脚下炸**，
         *       写这样的数据之前先想清楚；</li>
         *   <li>无论载荷是什么，都会在 NeoForge 游戏总线上发一条
         *       {@link StratagemSelfCallEvent} —— 那是"把效果交给别的模块"的唯一接口，
         *       例如 HD2Objectives 的目标终端上传（本模式的第一个使用者）。</li>
         * </ul>
         */
        SELF,
        /** 需要先锁定目标（未实现）。 */
        LASER_LOCK;

        public static TargetingMode parse(String raw) {
            if (raw == null) {
                return THROWN_BEACON;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** 冷却模型。 */
    public enum RechargeMode {
        /** 只有冷却，次数无限。 */
        COOLDOWN,
        /** 次数有限，每次呼叫扣一次，按 {@code cooldownTicks} 逐个回充。 */
        CHARGES;

        public static RechargeMode parse(String raw) {
            if (raw == null) {
                return COOLDOWN;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    public StratagemDefinition {
        // 不可变：外部拿到的是一个不能再被改的列表。校验器负责长度与内容。
        inputSequence = inputSequence == null ? List.of() : List.copyOf(inputSequence);
        source = source == null ? "unknown" : source;
    }

    /** 次数是否无限。 */
    public boolean unlimitedCharges() {
        return maxCharges < 0;
    }

    /** 序列的字符串形式（`URDR`），用于日志、命令输出与网络。 */
    public String sequenceString() {
        StringBuilder sb = new StringBuilder(inputSequence.size());
        for (StratagemDirection d : inputSequence) {
            sb.append(d.code());
        }
        return sb.toString();
    }

    /** 序列长度。 */
    public int sequenceLength() {
        return inputSequence.size();
    }

    /** HUD / 命令用的显示名，没有就退回 id 的 path。 */
    public String display() {
        return displayName == null || displayName.isBlank() ? id.getPath() : displayName;
    }

    @Override
    public String toString() {
        return id + "[" + sequenceString() + ", callIn=" + callInTicks
                + ", cd=" + cooldownTicks + ", charges=" + maxCharges
                + ", " + rechargeMode + ", " + (enabled ? "enabled" : "disabled") + "]";
    }
}
