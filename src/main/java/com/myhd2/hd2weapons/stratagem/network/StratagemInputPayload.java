package com.myhd2.hd2weapons.stratagem.network;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.StratagemService;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 客户端 → 服务端：一次战备按键意图。
 * <p>
 * <b>为什么只有一个字节的动作 + 一个字节的方向，而不是"完整序列"。</b>
 * 客户端如果一次把整条序列发过来，服务端就只能整体比对 —— 输错一个字符的反馈要等到
 * 最后一步才知道，而且"服务端权威推进输入进度"这件事就没了，变成"客户端说它对，
 * 服务端信了"。这里反过来：客户端每按一下发一下，服务端自己维护
 * {@code progressIndex} 与候选集，客户端只是采集和显示。
 * <p>
 * <b>两个字段都是显式有界的字节。</b> 要求"payload 字段长度有界"、
 * §17 要求"无界数组/list"禁止。这里根本没有集合字段，越界值在服务端按
 * {@link com.myhd2.hd2weapons.stratagem.StratagemRejectReason#MALFORMED} 拒绝。
 * <p>
 * <b>客户端不能表达的东西</b>：战备 id、伤害、落点、冷却。这些一个都不在 payload 里 ——
 * 不是"我们检查了它没被篡改"，而是<b>协议上就没有这个字段</b>。
 *
 * @param action    {@link #ACTION_BEGIN} / {@link #ACTION_DIRECTION} / {@link #ACTION_THROW}
 *                  / {@link #ACTION_CANCEL} / {@link #ACTION_ABANDON}
 * @param direction 方向编号（仅 {@code ACTION_DIRECTION} 有意义），0..{@link #MAX_DIRECTION}
 */
public record StratagemInputPayload(int action, int direction) implements CustomPacketPayload {

    /** 开始一次输入会话（按下战备键）。 */
    public static final int ACTION_BEGIN = 0;
    /** 输入一个方向。 */
    public static final int ACTION_DIRECTION = 1;
    /** 投出信标（序列已经完成，再按一次战备键）。 */
    public static final int ACTION_THROW = 2;
    /**
     * 取消**全部在飞呼叫**（信标 + 炮弹）。{@code /hd2stratagem cancel} 用。
     * <p>
     * ⚠️ <b>关面板不要用这个。</b> 见 {@link #ACTION_ABANDON}。
     */
    public static final int ACTION_CANCEL = 3;
    /**
     * 放弃**输入会话**（关面板时用）。<b>不碰在飞的呼叫。</b>
     * <p>
     * ⚠️ <b>为什么必须和 {@link #ACTION_CANCEL} 分开。</b>
     * 上一版这两件事共用 {@code ACTION_CANCEL}，于是"关面板"会连带取消全部在飞呼叫 ——
     * 玩家看到的是"按 H 收起战备栏，刚丢的战备球没了、炮弹也不炸了"。
     * <p>
     * 客户端当时是靠"只在 {@code INPUTTING} 才发"来回避的，但那个条件**会漂**：
     * r16 加了"投出之后自动重开输入会话"（让玩家能直接输下一个码），
     * 投出后阶段就变成了 {@code INPUTTING}，回避条件当场失效 —— 老 bug 原样复活。
     * <p>
     * <b>两个不同的用户意图，就不该共用同一个动作。</b> 分开之后，
     * 无论阶段怎么变，"关面板"都不可能再撤掉在飞的呼叫。
     */
    public static final int ACTION_ABANDON = 4;

    /** 动作编号上界，服务端用它做一次显式校验而不是靠 switch 的 default。 */
    public static final int MAX_ACTION = ACTION_ABANDON;
    /** 方向编号上界（四个方向）。 */
    public static final int MAX_DIRECTION = 3;

    public static final CustomPacketPayload.Type<StratagemInputPayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem_input"));

    /**
     * 手写 codec。
     * <p>
     * 两个字节的 payload 用 {@code StreamCodec.composite} 反而更啰嗦，而且手写能把
     * "写出去的一定是 byte"这件事摆在明面上 —— 读回来一定落在 0..255，
     * 越界只可能来自改过的客户端，而服务端会拒绝。
     */
    public static final StreamCodec<FriendlyByteBuf, StratagemInputPayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeByte(payload.action());
                        buf.writeByte(payload.direction());
                    },
                    buf -> new StratagemInputPayload(buf.readByte(), buf.readByte()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 客户端侧构造辅助。 */
    public static StratagemInputPayload begin() {
        return new StratagemInputPayload(ACTION_BEGIN, 0);
    }

    /** 客户端侧构造辅助。 */
    public static StratagemInputPayload direction(int directionIndex) {
        return new StratagemInputPayload(ACTION_DIRECTION, directionIndex);
    }

    /** 客户端侧构造辅助。 */
    public static StratagemInputPayload throwBeacon() {
        return new StratagemInputPayload(ACTION_THROW, 0);
    }

    /** 客户端侧构造辅助（{@code /hd2stratagem cancel}：取消全部在飞呼叫）。 */
    public static StratagemInputPayload cancel() {
        return new StratagemInputPayload(ACTION_CANCEL, 0);
    }

    /** 客户端侧构造辅助（关面板：只放弃输入会话，不动在飞的呼叫）。 */
    public static StratagemInputPayload abandon() {
        return new StratagemInputPayload(ACTION_ABANDON, 0);
    }

    /**
     * 服务端处理。
     * <p>
     * {@code enqueueWork} 是必须的：网络线程不能碰玩家状态、不能生成实体、不能发消息。
     */
    public static void handle(StratagemInputPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            StratagemService.handleInput(player, payload);
        });
    }
}
