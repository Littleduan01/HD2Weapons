package com.myhd2.hd2weapons.stratagem;

/**
 * 服务端拒绝一次请求的原因。
 * <p>
 * <b>为什么要枚举而不是字符串。</b> 拒绝原因会走网络（见 {@code StratagemStatePayload}），
 * 字符串要么无界、要么要额外校验长度；枚举走的是 {@link #index()}，天然有界，
 * 而且客户端的翻译键只在一处映射。
 * <p>
 * {@link #NONE} 是"没有拒绝"的显式值 —— 用 0 当"没有原因"，避免让"未初始化"和
 * "原因就是第一个枚举值"混在一起。
 */
public enum StratagemRejectReason {

    /** 没有拒绝，请求被接受。 */
    NONE,
    /** 玩家一个战备都没装备。 */
    NOT_EQUIPPED,
    /** 请求里的战备 id 不在定义表里。 */
    UNKNOWN_STRATAGEM,
    /** 战备存在但 {@code enabled=false}。 */
    DISABLED,
    /** 冷却未到。 */
    ON_COOLDOWN,
    /** 次数用光且尚未补充。 */
    NO_CHARGES,
    /** 当前不在输入阶段，却收到了方向输入。 */
    NOT_INPUTTING,
    /** 方向输错。按明确策略：整个会话重置，不是"忽略这一下"。 */
    WRONG_INPUT,
    /** 输入完成后匹配到不止一个战备（数据里序列重复或互为前缀）。 */
    AMBIGUOUS_SEQUENCE,
    /** 还没到 READY_TO_THROW 就请求投出。 */
    NOT_READY_TO_THROW,
    /** 已经有一次 call 在进行中。 */
    ALREADY_ACTIVE,
    /** 序列字段本身不合法（空、超长、含未知字符）。 */
    INVALID_SEQUENCE,
    /** payload 字段越界或不可解析 —— 安全边界，不是玩法反馈。 */
    MALFORMED,
    /** 玩家状态不允许（死亡、旁观、非 ServerPlayer）。 */
    NOT_ALLOWED,

    /**
     * A mission stratagem entered away from the objective it operates.
     *
     * <p>{@code Category.OBJECTIVE} stratagems are offered only where they apply — HD2 lists
     * 「上传数据」 at the terminal and nowhere else. This is the input half of that rule; the loadout
     * half leaves the entry out of the menu. Both read {@code StratagemAvailability}, so the menu and
     * the refusal cannot disagree.
     *
     * <p>Added at the end rather than inserted, because {@link #index()} is the wire value: an enum
     * constant in the middle would silently renumber every reason after it and make a client built
     * against the old jar print the wrong message.
     */
    NOT_AT_OBJECTIVE,

    /**
     *  #3: a mission-side resolve was refused (no waiting target / wrong world /
     * empty pool). The player dialed and threw, so this is the "spent it and nothing happened"
     * feedback the 2026-10-05 live test flagged as missing. Appended at the end — see the wire
     * numbering note above.
     */
    NO_VALID_TARGET,
    /** Occupied fifth slot and no free inventory space. Nothing was displaced or spent. */
    BALL_SLOT_FULL;

    /** 网络使用的稳定编号。 */
    public int index() {
        return this.ordinal();
    }

    /**
     * 按网络编号还原。
     *
     * @return 匹配的原因，或 {@link #MALFORMED}（越界时按最保守的原因处理，不抛异常）
     */
    public static StratagemRejectReason byIndex(int index) {
        StratagemRejectReason[] all = values();
        return index < 0 || index >= all.length ? MALFORMED : all[index];
    }

    /** 客户端翻译键。 */
    public String translationKey() {
        return "hd2weapons.stratagem.reason." + name().toLowerCase(java.util.Locale.ROOT);
    }
}
