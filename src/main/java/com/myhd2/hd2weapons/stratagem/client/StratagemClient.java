package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.registry.HD2WeaponEntities;
import com.myhd2.hd2weapons.registry.HD2WeaponItems;
import com.myhd2.hd2weapons.stratagem.entity.StratagemBeaconEntity;
import com.myhd2.hd2weapons.stratagem.network.StratagemBridges;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/**
 * 战备的客户端装配（仅客户端）。
 * <p>
 * <b>不写 {@code bus = MOD}。</b> NeoForge 21.1 已把 {@code EventBusSubscriber.bus()} 标记为
 * 待删除 —— 它会按事件是否实现 {@code IModBusEvent} 自行决定总线。项目里既有的
 * {@code HD2WeaponsClient} 就是在同一个类上同时订阅了 mod 总线（{@code RegisterKeyMappingsEvent}）
 * 与游戏总线（{@code ClientTickEvent.Post}）而不写 bus，因此这里跟随它。
 * <p>
 * <b>默认方向键是 HD2 风格的 {@code W / D / S / A}。</b>
 * 当方向键与移动键重叠时，{@code StratagemClientTick.onMovementInput} 会在
 * {@code INPUTTING} 阶段自动锁住移动，防止输入指令时乱跑；所有键位都可以在控制设置里重绑。
 * <p>
 * <b>为什么不占用 R / V / B。</b> R 是 TaCZ 换弹；V 在
 * {@code HD2WeaponsClient} 的注释里明确记着"曾经和 TaCZ 冲突过"；B 是本项目
 * 已经用掉的弹药切换键。
 * <p>
 * <b>{@code value = Dist.CLIENT} 是硬约束。</b> 这个类引用了 {@code GuiGraphics}、
 * {@code ThrownItemRenderer} 等客户端类型，专用服务端上必须一个都不加载。
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID, value = Dist.CLIENT)
public final class StratagemClient {

    /** 战备键。按一下开始输入，序列完成后按一下投出。 */
    public static final KeyMapping STRATAGEM_KEY = new KeyMapping(
            "key.hd2weapons.stratagem",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_LEFT_CONTROL,
            "key.categories.hd2weapons");

    /** 切换战备面板的打开方式（点击式 / 长按式）。默认不绑键 —— 见 Controls。 */
    public static final KeyMapping TOGGLE_PANEL_MODE = new KeyMapping(
            "key.hd2weapons.stratagem_panel_mode", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(),
            "key.categories.hd2weapons");

    public static final KeyMapping DIR_UP = directionKey("stratagem_up", GLFW.GLFW_KEY_W);
    public static final KeyMapping DIR_RIGHT = directionKey("stratagem_right",
            GLFW.GLFW_KEY_D);
    public static final KeyMapping DIR_DOWN = directionKey("stratagem_down", GLFW.GLFW_KEY_S);
    public static final KeyMapping DIR_LEFT = directionKey("stratagem_left", GLFW.GLFW_KEY_A);

    private StratagemClient() {
    }

    private static KeyMapping directionKey(String name, int keyCode) {
        return new KeyMapping("key.hd2weapons." + name, KeyConflictContext.IN_GAME,
                InputConstants.Type.KEYSYM, keyCode, "key.categories.hd2weapons");
    }

    /**
     * 装上客户端桥。
     * <p>
     * <b>必须在收到任何状态包之前完成。</b> {@code StratagemStatePayload} 的处理走
     * {@link StratagemBridges}，而 {@code FMLClientSetupEvent} 在进入世界之前就跑了，
     * 所以时序是安全的。
     */
    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        StratagemBridges.installClient(new com.myhd2.hd2weapons.stratagem.network
                .StratagemClientBridge() {
            @Override
            public void onState(com.myhd2.hd2weapons.stratagem.network.StratagemStatePayload
                                        payload) {
                StratagemClientState.onState(payload);
            }

            @Override
            public void onLoadout(com.myhd2.hd2weapons.stratagem.network.StratagemLoadoutPayload
                                          payload) {
                StratagemClientState.onLoadout(payload);
            }

            @Override
            public void onImpact(com.myhd2.hd2weapons.stratagem.network.StratagemImpactPayload
                                         payload) {
                StratagemClientState.onImpact(payload);
            }

            @Override
            public void onProgress(com.myhd2.hd2weapons.stratagem.network.StratagemProgressPayload
                                           payload) {
                StratagemClientState.onProgress(payload);
            }
        });
    }

    @SubscribeEvent
    public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(STRATAGEM_KEY);
        event.register(TOGGLE_PANEL_MODE);
        event.register(DIR_UP);
        event.register(DIR_RIGHT);
        event.register(DIR_DOWN);
        event.register(DIR_LEFT);
    }

    /**
     * 注册战备 HUD。
     * <p>
     * {@code registerAboveAll}：战备提示要盖在血条 / 快捷栏之上，否则被挡住就看不清序列了。
     */
    @SubscribeEvent
    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAboveAll(
                ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "stratagem"),
                new StratagemHud());
    }

    /**
     * 信标用原版的投掷物渲染器。
     * <p>
     * {@link ThrownItemRenderer} 会画出 {@code getDefaultItem()} 返回的物品，
     * 因此信标不需要自制模型 / 贴图 / 渲染器 —— 这正是
     * "第一版无需正式美术"和 §17 "能用 vanilla 的不要重复造"的落点。
     */
    /**
     * 注册战备球的客户端扩展：3D 手持模型 + 瞄准时的手臂姿势。
     * <p>
     * 这是"零依赖把球画进手里"的接入点 —— 不引任何第三方 mod，
     * 直接用我们自己那套 HD2 网格渲染。
     */
    @SubscribeEvent
    public static void onRegisterClientExtensions(
            net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent event) {
        event.registerItem(new StratagemBallClientExtensions(), HD2WeaponItems.STRATAGEM_BALL);
    }

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        // 信标改成自写的渲染器：球用 HD2 提取的网格，落地后加一根通天红色光柱。
        // 早先用的是原版 ThrownItemRenderer（画一个末地烛），实测反馈"不像战备球"。
        event.registerEntityRenderer(HD2WeaponEntities.STRATAGEM_BEACON.get(),
                StratagemBeaconRenderer::new);

        // 炮弹与超级驱逐舰走自写的三角网格渲染器 —— 它们的网格是从 HD2 提取/烘出来的，
        // 原版的长方体模型系统表达不了（见 MeshModel 的类注释）。
        event.registerEntityRenderer(HD2WeaponEntities.ORBITAL_SHELL.get(),
                OrbitalShellRenderer::new);
        event.registerEntityRenderer(HD2WeaponEntities.SUPER_DESTROYER.get(),
                SuperDestroyerRenderer::new);
    }
}
