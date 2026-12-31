package com.myhd2.hd2weapons.stratagem;

/**
 * 一个方向输入。
 * <p>
 * <b>为什么用枚举而不是 int。</b> 方向会出现在三个地方：定义 JSON、网络 payload、输入会话。
 * 三处都用同一个枚举，序列的合法性就只在一个地方定义，不会出现"JSON 里写 UP、网络里传 2、
 * 会话里当 0"这种三套编号并存的老问题。
 * <p>
 * <b>网络边界靠 {@link #index()} 而不是 {@code ordinal()}。</b> 两者目前相同，但
 * {@code ordinal()} 会在有人往中间插一个常量时静默错位，而 {@link #index()} 是显式契约：
 * 协议里传的就是这个数，客户端和服务器各自按它还原。
 */
public enum StratagemDirection {

    /** 上 */
    UP('U'),
    /** 右 */
    RIGHT('R'),
    /** 下 */
    DOWN('D'),
    /** 左 */
    LEFT('L');

    private final char code;

    StratagemDirection(char code) {
        this.code = code;
    }

    /**
     * 定义 JSON 里的单字符代码（`U` / `R` / `D` / `L`）。
     * <p>
     * HUD 直接画这四个字母，不画箭头。理由：MC 默认字体对 U+2190..2193 的覆盖靠
     * Unifont 兜底，缺字形时会渲染成空白方块 —— 一个只在客户端缺字形时才出现的
     * 显示 bug，在没有实机验证的条件下不值得冒。字母还有一个好处：
     * 与 JSON 里的写法完全一致，对着日志和定义文件能一眼对上。
     */
    public char code() {
        return code;
    }

    /**
     * HUD 上画的箭头符号。
     * <p>
     * <b>为什么用 Unicode 箭头而不是贴图。</b> 贴图版（HD2 的 `arrows.png`）试过一版，
     * 但符号版的优势是：颜色可以随便改（黄/红/灰只需要换一个颜色值），
     * 而且和面板里的序列文字是同一套字符，不用维护两套映射。
     * <p>
     * U+2190..2193 在 MC 默认字体的 Unifont 兜底里有字形。**如果哪天出现方块字**，
     * 说明字体包被换掉了 —— 那就退回 {@link #code()} 的字母。
     */
    public String glyph() {
        return switch (this) {
            case UP -> "\u2191";
            case RIGHT -> "\u2192";
            case DOWN -> "\u2193";
            case LEFT -> "\u2190";
        };
    }

    /**
     * 把 {@code "URDR"} 这样的代码串转成箭头串。
     * <p>
     * 认不出来的字符原样保留 —— 这样即使序列里混进了什么奇怪的东西，
     * 玩家也能看见"有个怪字符"，而不是它凭空消失。
     */
    public static String glyphs(String code) {
        if (code == null || code.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(code.length());
        for (int i = 0; i < code.length(); i++) {
            StratagemDirection dir = byCode(code.charAt(i));
            out.append(dir == null ? code.charAt(i) : dir.glyph());
        }
        return out.toString();
    }

    /** 网络与数组下标使用的稳定编号。**不要**改成 {@code ordinal()}。 */
    public int index() {
        return this.ordinal();
    }

    /** 方向总数，客户端发送前用它做上界校验。 */
    public static int count() {
        return values().length;
    }

    /**
     * 按代码字符还原。
     *
     * @return 匹配的方向，或 {@code null}（未知字符不抛异常，交给调用方计入校验错误）
     */
    public static StratagemDirection byCode(char c) {
        char upper = Character.toUpperCase(c);
        for (StratagemDirection d : values()) {
            if (d.code == upper) {
                return d;
            }
        }
        return null;
    }

    /**
     * 按网络编号还原。
     *
     * @return 匹配的方向，或 {@code null}（越界不抛异常，调用方按 MALFORMED 拒绝）
     */
    public static StratagemDirection byIndex(int index) {
        StratagemDirection[] all = values();
        return index < 0 || index >= all.length ? null : all[index];
    }
}
