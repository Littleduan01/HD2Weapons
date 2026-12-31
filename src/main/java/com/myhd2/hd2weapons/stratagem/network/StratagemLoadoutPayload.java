package com.myhd2.hd2weapons.stratagem.network;

import com.myhd2.hd2weapons.HD2Weapons;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/**
 * 服务端 → 客户端：这个玩家**装备了什么**。
 * <p>
 * <b>为什么不能塞进 {@link StratagemStatePayload}。</b> 那个包描述的是"当前这一次交互"，
 * 而左侧战备面板要显示的是"我带了哪几件、各自的码是什么、各自还要等多久" ——
 * 是一个长度可变的清单。把它塞进状态包会让每次按键都重发一遍整张表。
 * <p>
 * <b>只在变化时发</b>：登录 / {@code give} / {@code take} / 一次呼叫结束（冷却开始）。
 * 冷却剩余时间是客户端本地倒计时的，所以**不需要**为了数字变化而重发。
 * <p>
 * <b>字段全部有界<条目数 ≤ {@link #MAX_ENTRIES}，每个字符串都有长度上界。
 * 客户端拿到的是一份"可以画"的快照，不含任何权威判定所需的输入。
 *
 * @param entries 装备清单，增援在首位，其余按装备顺序排列
 */
public record StratagemLoadoutPayload(List<Entry> entries) implements CustomPacketPayload {

    /** 面板最多显示多少件。超过这个数不是玩法需求，是数据出了问题。 */
    public static final int MAX_ENTRIES = 16;
    /** id 与显示名的长度上界。 */
    public static final int MAX_ID = 96;
    public static final int MAX_NAME = 64;
    /** 方向序列的长度上界，与 {@code StratagemDefinition.MAX_SEQUENCE_LENGTH} 对齐。 */
    public static final int MAX_SEQUENCE = 8;

    public static final CustomPacketPayload.Type<StratagemLoadoutPayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem_loadout"));

    /**
     * 一件装备在客户端要画出来的全部信息。
     *
     * @param id          战备 id
     * @param name        显示名（中文优先，来自定义 JSON）
     * @param sequence    方向序列（`URDR`）
     * @param cooldown    剩余冷却或增援补给 tick（客户端本地倒计时）
     * @param charges     剩余次数，-1 = 无限
     * @param maxCharges  次数上限，-1 = 无限
     */
    public record Entry(String id, String name, String sequence, int cooldown, int charges,
                        int maxCharges) {

        public boolean isReinforcement() {
            return "hd2weapons:reinforce".equals(id);
        }

        public ResourceLocation key() {
            return ResourceLocation.tryParse(id);
        }

        /**
         * 图标贴图路径。
         * <p>
         * 由 id 的 path 推出来：{@code hd2weapons:orbital_precision_strike}
         * → {@code hd2weapons:textures/gui/stratagem/orbital_precision_strike.png}。
         * 图标 PNG 是 {@code tools/hd2_stratagem_icons.py} 从 HD2 的矢量图标转出来的，
         * 文件名就是照 id 起的 —— 因此这里不需要再多一个 schema 字段。
         */
        public ResourceLocation icon() {
            ResourceLocation parsed = key();
            String path = parsed == null ? "unknown" : parsed.getPath();
            return ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID,
                    "textures/gui/stratagem/" + path + ".png");
        }

        /**
         * 冷却时用的**灰度**图标。
         * <p>
         * 灰度版是 {@code tools/hd2_stratagem_icons.py} 离线生成的（`*_gray.png`），
         * 不是运行时染色的 —— {@code GuiGraphics} 没有"给贴图染色"的接口，
         * 而叠一层半透明灰只会让它变暗，不会变成灰色。
         */
        public ResourceLocation iconGray() {
            ResourceLocation parsed = key();
            String path = parsed == null ? "unknown" : parsed.getPath();
            return ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID,
                    "textures/gui/stratagem/" + path + "_gray.png");
        }
    }

    public static final StreamCodec<FriendlyByteBuf, StratagemLoadoutPayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        List<Entry> list = payload.entries();
                        buf.writeVarInt(list.size());
                        for (Entry entry : list) {
                            buf.writeUtf(entry.id(), MAX_ID);
                            buf.writeUtf(entry.name(), MAX_NAME);
                            buf.writeUtf(entry.sequence(), MAX_SEQUENCE);
                            buf.writeVarInt(entry.cooldown());
                            buf.writeVarInt(entry.charges());
                            buf.writeVarInt(entry.maxCharges());
                        }
                    },
                    buf -> {
                        int count = buf.readVarInt();
                        if (count < 0 || count > MAX_ENTRIES) {
                            // 越界 = 畸形包。读一条空的收场，而不是按它说的数量分配内存。
                            throw new io.netty.handler.codec.DecoderException(
                                    "stratagem loadout entry count out of range: " + count);
                        }
                        List<Entry> list = new ArrayList<>(count);
                        for (int i = 0; i < count; i++) {
                            list.add(new Entry(
                                    buf.readUtf(MAX_ID),
                                    buf.readUtf(MAX_NAME),
                                    buf.readUtf(MAX_SEQUENCE),
                                    buf.readVarInt(),
                                    buf.readVarInt(),
                                    buf.readVarInt()));
                        }
                        return new StratagemLoadoutPayload(list);
                    });

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 客户端处理。走 bridge，理由同 {@link StratagemStatePayload}：
     * 这个类在专用服务端上也会被加载，不能直接引用 {@code client} 包里的类。
     */
    public static void handle(StratagemLoadoutPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> StratagemBridges.client().onLoadout(payload));
    }
}
