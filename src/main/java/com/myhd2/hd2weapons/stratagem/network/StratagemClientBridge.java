package com.myhd2.hd2weapons.stratagem.network;

/**
 * 战备网络层到客户端实现的桥。
 * <p>
 * <b>接口本身放在 {@code network} 包而不是 {@code client} 包，且不引用任何客户端类。</b>
 * 因此专用服务端可以安全地加载它 —— {@code StratagemStatePayload} 在服务端也会被加载
 * （codec 要注册），而它引用的就是这里的接口。
 * <p>
 * 这与 HD2Core 的 {@code HD2ClientBridge} / {@code HD2Bridges} 是同一个模式，
 * 也是 {@code ARCHITECTURE.md} §2.2 定下的项目级约束：{@code client} 包内的类
 * 绝不能被服务端触达。
 */
public interface StratagemClientBridge {

    /** 收到服务端的权威状态。 */
    void onState(StratagemStatePayload payload);

    /** 收到装备清单（左侧战备面板要显示的那张表）。 */
    void onLoadout(StratagemLoadoutPayload payload);

    /** 附近炸了一下 —— 镜头抖一下。 */
    void onImpact(StratagemImpactPayload payload);

    /**
     * 某件战备的进度条走到了哪（0..1）。{@code payload.active() == false} 表示清除。
     * <p>
     * 与 {@link #onLoadout} 分开：那份清单是"变了才发 + 客户端自己倒计时"，
     * 而进度取决于玩家是否还站在终端旁，客户端外推不出来。
     */
    void onProgress(StratagemProgressPayload payload);
}
