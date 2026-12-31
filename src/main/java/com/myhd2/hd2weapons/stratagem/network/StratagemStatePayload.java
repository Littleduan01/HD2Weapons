package com.myhd2.hd2weapons.stratagem.network;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.StratagemPhase;
import com.myhd2.hd2weapons.stratagem.StratagemRejectReason;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 → 客户端：本地玩家的战备运行时状态。
 * <p>
 * <b>只在状态迁移时发，不是每 tick。</b> 明确禁止"每 tick 全量同步 cooldown"。
 * 这个 payload 承载的是"刚刚发生了什么"，客户端拿到之后自己用本地 tick 把
 * {@link #durationTicks()} 倒计时下去。因此一次完整呼叫总共只产生
 * 大约 6 个包（开始输入 / 每步输入 / 就绪 / 投出 / 落地 / 执行进入冷却），
 * 而不是"信标每飞一 tick 发一次坐标"。
 * <p>
 * <b>客户端没有权威。</b> 这里的字段全部是服务端的读数，客户端只负责画。
 * 客户端本地倒计时到 0 并不代表服务端认为冷却结束了 —— 它只影响 HUD 上的数字，
 * 真正的判定在 {@code StratagemPlayerState.usability} 里，用服务端自己的 tick 算。
 *
 * @param phase         当前阶段（{@link StratagemPhase#index()}）
 * @param stratagemId   当前相关的战备 id；空串 = 没有
 * @param sequence      要显示的方向序列（`URDR`）；空串 = 不显示
 * @param progressIndex 已经输入成功的方向个数（HUD 用它高亮）
 * @param durationTicks 当前阶段的剩余时长（冷却剩余 / call-in 剩余），0 = 没有可倒计时的东西
 * @param charges       剩余次数，{@code -1} = 无限
 * @param reason        最近一次拒绝的原因（{@link StratagemRejectReason#index()}）
 */
public record StratagemStatePayload(
        int phase,
        String stratagemId,
        String sequence,
        int progressIndex,
        int durationTicks,
        int charges,
        int reason) implements CustomPacketPayload {

    /** id 字段的网络长度上界。 */
    public static final int MAX_ID_LENGTH = 96;
    /** 序列字段的网络长度上界，与 {@code StratagemDefinition.MAX_SEQUENCE_LENGTH} 对齐。 */
    public static final int MAX_SEQUENCE_LENGTH = 8;

    public static final CustomPacketPayload.Type<StratagemStatePayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem_state"));

    /**
     * 手写 codec，不用 {@code StreamCodec.composite}。
     * <p>
     * 两个理由：一是字段有 7 个而 composite 在 1.21.1 只有 1..6 元重载；
     * 二是手写能把<b>每个字符串的长度上界</b>写死（{@code writeUtf(s, max)}），
     * 这正是要的"payload 字段长度有界"。
     * <p>
     * 泛型参数是 {@link FriendlyByteBuf} 而不是 netty 的 {@code ByteBuf}：
     * {@code writeUtf} / {@code writeVarInt} 是 MC 加在 {@code FriendlyByteBuf} 上的，
     * 不是 netty 原生方法。{@code FriendlyByteBuf} 是 {@code RegistryFriendlyByteBuf}
     * 的父类，因此仍然满足注册接口的 {@code ? super RegistryFriendlyByteBuf}。
     */
    public static final StreamCodec<FriendlyByteBuf, StratagemStatePayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeByte(payload.phase());
                        buf.writeUtf(payload.stratagemId(), MAX_ID_LENGTH);
                        buf.writeUtf(payload.sequence(), MAX_SEQUENCE_LENGTH);
                        buf.writeVarInt(payload.progressIndex());
                        buf.writeVarInt(payload.durationTicks());
                        buf.writeVarInt(payload.charges());
                        buf.writeByte(payload.reason());
                    },
                    buf -> new StratagemStatePayload(
                            buf.readByte(),
                            buf.readUtf(MAX_ID_LENGTH),
                            buf.readUtf(MAX_SEQUENCE_LENGTH),
                            buf.readVarInt(),
                            buf.readVarInt(),
                            buf.readVarInt(),
                            buf.readByte()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public StratagemPhase phaseEnum() {
        StratagemPhase[] all = StratagemPhase.values();
        return phase < 0 || phase >= all.length ? StratagemPhase.IDLE : all[phase];
    }

    public StratagemRejectReason reasonEnum() {
        return StratagemRejectReason.byIndex(reason);
    }

    /** 有没有 id。 */
    public boolean hasStratagem() {
        return !stratagemId.isEmpty();
    }

    /** id 的 {@link ResourceLocation} 形式，解析不了就 null。 */
    public ResourceLocation stratagemKey() {
        return ResourceLocation.tryParse(stratagemId);
    }

    /**
     * 客户端处理。
     * <p>
     * <b>不直接引用任何 client 包里的类。</b> 走 {@link StratagemBridges} —— 这个类
     * 在专用服务端上也会被加载（codec 要注册），直接引用客户端类会让服务端在
     * 类校验阶段就可能去解析一个只存在于客户端的类型。HD2Core 已经用同一个模式
     * 解决过这个问题（见 {@code ARCHITECTURE.md} §2.2）。
     */
    public static void handle(StratagemStatePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> StratagemBridges.client().onState(payload));
    }
}
