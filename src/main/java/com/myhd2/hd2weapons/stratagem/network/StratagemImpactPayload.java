package com.myhd2.hd2weapons.stratagem.network;

import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 → 客户端：**这儿刚炸了一下**，镜头抖一下。
 * <p>
 * <b>为什么单独一条包，而不是让客户端自己看粒子。</b> 客户端当然能看见爆炸粒子，
 * 但"看见粒子"和"知道这是一次需要震屏的打击"是两件事：粒子是纯视觉，
 * 而且远处的爆炸粒子会被裁掉。震屏是一条**事件**，得由服务端说。
 * <p>
 * <b>只发给附近的人。</b> 服务端在发射时按半径筛一遍（见
 * {@code StratagemService.onShellImpact}）—— 全世界广播一条震动是没必要的流量。
 * <p>
 * <b>力度由服务端给，客户端只负责衰减。</b> 客户端不参与"该不该震"的判断，
 * 因此改过的客户端最多让自己多抖两下，影响不到别人。
 *
 * @param x     爆炸点
 * @param y     爆炸点
 * @param z     爆炸点
 * @param power 强度 0..1（服务端已 clamp）
 */
public record StratagemImpactPayload(float x, float y, float z, float power)
        implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<StratagemImpactPayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem_impact"));

    public static final StreamCodec<FriendlyByteBuf, StratagemImpactPayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeFloat(payload.x());
                        buf.writeFloat(payload.y());
                        buf.writeFloat(payload.z());
                        buf.writeFloat(payload.power());
                    },
                    buf -> new StratagemImpactPayload(
                            buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 客户端处理。走 bridge，理由同其它下行包（服务端不加载任何客户端类）。 */
    public static void handle(StratagemImpactPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> StratagemBridges.client().onImpact(payload));
    }
}
