package com.myhd2.hd2weapons.stratagem.network;

/**
 * 持有客户端侧的 {@link StratagemClientBridge} 实现。
 * <p>
 * 专用服务端上永远是空实现，因此没有任何客户端类会被加载。
 * 与 HD2Core 的 {@code HD2Bridges} 同构。
 */
public final class StratagemBridges {

    private static volatile StratagemClientBridge client = NoOp.INSTANCE;

    private StratagemBridges() {
    }

    public static StratagemClientBridge client() {
        return client;
    }

    /** 只在客户端发行版调用一次。 */
    public static void installClient(StratagemClientBridge bridge) {
        client = bridge == null ? NoOp.INSTANCE : bridge;
    }

    private enum NoOp implements StratagemClientBridge {
        INSTANCE;

        @Override
        public void onState(StratagemStatePayload payload) {
            // 服务端从不处理发给客户端的 payload，所以这里永远不会被调用。
        }

        @Override
        public void onLoadout(StratagemLoadoutPayload payload) {
            // 同上。
        }

        @Override
        public void onImpact(StratagemImpactPayload payload) {
            // 同上。
        }

        @Override
        public void onProgress(StratagemProgressPayload payload) {
            // 同上。
        }
    }
}
