package com.myhd2.hd2weapons.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * HD2Weapons 的**客户端**配置。
 * <p>
 * 只有一项：战备面板的打开方式。它是个纯显示偏好，跟服务端无关，
 * 所以走 {@code ModConfig.Type.CLIENT}（写进 {@code config/hd2weapons-client.toml}），
 * 不占服务端配置也不进同步。
 * <p>
 * 运行时可以用键位 {@code 切换战备面板模式} 直接切，改完会**尽力**写回配置文件 ——
 * 写不进去（配置还没加载）也不影响本次会话。
 */
public final class HD2WeaponClientConfig {

    /** 战备面板的打开方式。 */
    public enum PanelOpenMode {
        /**
         * 点击式（默认，= 一直以来的行为）：面板在"输入中 / 就绪 / 呼叫进行中"期间常驻。
         */
        TOGGLE,
        /**
         * 长按式：**只有一直按住打开键才显示**，松手就关。
         */
        HOLD,
    }

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.EnumValue<PanelOpenMode> PANEL_OPEN_MODE = BUILDER
            .comment("战备面板的打开方式：",
                    "  TOGGLE = 点击式。进入输入状态后常驻显示（默认）",
                    "  HOLD   = 长按式。只有按住打开键时才显示，松手就关",
                    "游戏里可以用键位「切换战备面板模式」直接切。")
            .defineEnum("panelOpenMode", PanelOpenMode.TOGGLE);

    public static final ModConfigSpec SPEC = BUILDER.build();

    /**
     * 运行时的当前值。
     * <p>
     * 有它就不必每次都去问 {@link ModConfigSpec}（那个在未加载时会抛异常）。
     * 键位切换改的是这里，然后尽力写回配置。
     */
    private static PanelOpenMode runtime;

    private HD2WeaponClientConfig() {
    }

    /** 当前模式。配置没加载时退回 {@link PanelOpenMode#TOGGLE}。 */
    public static PanelOpenMode mode() {
        if (runtime == null) {
            try {
                runtime = PANEL_OPEN_MODE.get();
            } catch (IllegalStateException notLoaded) {
                runtime = PanelOpenMode.TOGGLE;
            }
        }
        return runtime;
    }

    /** 在两种模式之间切一次，并尽力持久化。 */
    public static PanelOpenMode toggle() {
        runtime = mode() == PanelOpenMode.TOGGLE
                ? PanelOpenMode.HOLD : PanelOpenMode.TOGGLE;
        try {
            PANEL_OPEN_MODE.set(runtime);
        } catch (IllegalStateException notLoaded) {
            // 配置没加载（比如在标题界面切的）—— 本次会话仍然生效，只是不落盘。
        }
        return runtime;
    }
}
