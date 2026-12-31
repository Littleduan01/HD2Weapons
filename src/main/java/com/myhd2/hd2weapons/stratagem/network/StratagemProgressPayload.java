package com.myhd2.hd2weapons.stratagem.network;

import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 → 客户端：**这件战备的进度条走到哪了**（0..1）。
 *
 * <p><b>为什么单独一条包，而不是塞进 loadout。</b> loadout 是"变了才发"，冷却靠客户端本地倒计时
 * （见 {@code StratagemClientState.loadoutCooldown}）——那套办法对进度**不成立**：进度取决于玩家
 * 是不是还站在终端旁，客户端没法外推。若把它塞进 loadout，就得为了进度不断重发整份清单。
 * 这是它自己的事实，所以走自己的包。
 *
 * <p><b>节流由服务端做。</b> 发布方每 10 tick（0.5 秒）发一次，见
 * {@code TerminalComponent.publishUploadProgress}。整百分比的进度条和每 tick 刷新的看起来一样，
 * 而流量差 20 倍。
 *
 * <p><b>只发给半径内的人。</b> 与服务端算上传速率用的是同一份名单，所以进度条只出现在
 * "他的在场正在维持这次上传"的玩家那里。
 *
 * @param stratagemId 哪件战备
 * @param progress    0..1，服务端已 clamp；1.0 表示完成
 * @param active      false 表示**清除**进度条（上传被中断、完成、或玩家走开）
 */
public record StratagemProgressPayload(ResourceLocation stratagemId, float progress,
                                       boolean active) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<StratagemProgressPayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem_progress"));

    public static final StreamCodec<FriendlyByteBuf, StratagemProgressPayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeResourceLocation(payload.stratagemId());
                        buf.writeFloat(payload.progress());
                        buf.writeBoolean(payload.active());
                    },
                    buf -> new StratagemProgressPayload(
                            buf.readResourceLocation(), buf.readFloat(), buf.readBoolean()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 客户端处理。走 bridge，理由同其它下行包（服务端不加载任何客户端类）。 */
    public static void handle(StratagemProgressPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> StratagemBridges.client().onProgress(payload));
    }
}
