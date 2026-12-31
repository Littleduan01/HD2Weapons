package com.myhd2.hd2weapons.stratagem.network;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * 战备网络通道的注册与发送。
 * <p>
 * <b>只增加两个 payload。</b> 要求"只增加必要 payload"，这里就是下限：
 * 一个上行（意图）、一个下行（权威状态）。没有"每 tick 同步"、没有"信标坐标流"、
 * 没有"冷却全量表"。信标的位置同步完全交给原版实体同步机制
 * （{@code StratagemBeaconEntity} 是一个普通的、会被客户端跟踪的实体）——
 * §17 说"能用 vanilla entity sync 的不要重复造协议"。
 */
public final class StratagemNetworking {

    /**
     * 战备通道自己的版本号。
     * <p>
     * 与 HD2Core 的 {@code HD2Protocol.VERSION} <b>无关</b>：战备不参与握手，
     * 改这里不会动协议兼容性（要求 HD2Core handshake 不受影响）。
     */
    public static final String CHANNEL_VERSION = "1";

    private StratagemNetworking() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(CHANNEL_VERSION);
        // 上行：客户端意图。服务端处理。
        registrar.playToServer(StratagemInputPayload.TYPE, StratagemInputPayload.CODEC,
                StratagemInputPayload::handle);
        // 下行：服务端权威状态。客户端处理（经 bridge，服务端不加载任何客户端类）。
        registrar.playToClient(StratagemStatePayload.TYPE, StratagemStatePayload.CODEC,
                StratagemStatePayload::handle);
        // 下行：装备清单。只在变化时发（登录 / give / take / 一次呼叫结束），不是每 tick。
        registrar.playToClient(StratagemLoadoutPayload.TYPE, StratagemLoadoutPayload.CODEC,
                StratagemLoadoutPayload::handle);
        // 下行：打击落地 —— 震屏。只在爆炸那一瞬间发一次，且只发给附近的人。
        registrar.playToClient(StratagemImpactPayload.TYPE, StratagemImpactPayload.CODEC,
                StratagemImpactPayload::handle);
        // 下行：进度条。节流由发布方做（每 10 tick），且只发给半径内的人。
        registrar.playToClient(StratagemProgressPayload.TYPE, StratagemProgressPayload.CODEC,
                StratagemProgressPayload::handle);
    }

    /**
     * 给一个玩家发一条进度。{@code active=false} 表示清除进度条。
     */
    public static void sendProgress(ServerPlayer player, StratagemProgressPayload payload) {
        if (player == null || payload == null) {
            return;
        }
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, payload);
    }

    /** 给一个玩家发一份状态。 */
    public static void sendState(ServerPlayer player, StratagemStatePayload payload) {
        if (player == null) {
            return;
        }
        // PacketDistributor 而不是 player.connection.send(...)：payload 不是 Packet，
        // 需要包一层 ClientboundCustomPayloadPacket；NeoForge 已经把这层封装好了。
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, payload);
    }

    /** 给一个玩家发一份装备清单。 */
    public static void sendLoadout(ServerPlayer player, StratagemLoadoutPayload payload) {
        if (player == null) {
            return;
        }
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, payload);
    }

    /**
     * 把一次打击的震屏发给附近的人。
     * <p>
     * 用 {@code sendToPlayersNear}（NeoForge 自带的有界半径筛选），不是全世界广播 ——
     * 一次 200 格外的爆炸不该让所有人都抖一下。
     */
    public static void sendImpactNear(ServerLevel level, Vec3 at, double radius, float power) {
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayersNear(level, null,
                at.x, at.y, at.z, radius, new StratagemImpactPayload(
                        (float) at.x, (float) at.y, (float) at.z, power));
    }
}
