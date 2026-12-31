package com.myhd2.hd2weapons.stratagem.client;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.registry.HD2WeaponItems;
import com.myhd2.hd2weapons.stratagem.StratagemDirection;
import com.myhd2.hd2weapons.stratagem.StratagemPhase;
import com.myhd2.hd2weapons.stratagem.StratagemReadiness;
import com.myhd2.hd2weapons.stratagem.network.StratagemInputPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 战备的客户端按键与鼠标采集（game bus，仅客户端）。
 * <p>
 * <b>客户端在这里做的只有三件事</b>（的原话）：采集输入、显示进度、发送请求。
 * 这里没有任何一处判断"这次呼叫会不会成功"—— 那是服务端的事，客户端连战备定义都不加载。
 * <p>
 * <b>投掷用鼠标，不用额外按键。</b> 序列走完之后服务端会把战备球塞进主手，
 * 于是"怎么用"这件事就有现成的答案：**左键丢出去、长按右键瞄准**。
 * 这两条都在 {@link InputEvent.InteractionKeyMappingTriggered} 里拦下来 ——
 * 那个事件是**可取消的**，取消之后原版的动作（左键挥拳 / 右键使用物品）就不会发生。
 * 不拦的话，玩家会在丢球的同一瞬间把自己脚下的方块挖掉。
 * <p>
 * <b>瞄准是纯客户端的。</b> 它只画一条预测弹道 + 落点，不发任何包；
 * 真正的落点永远由服务端的信标物理决定（客户端连"我想让它落在哪"都没法说）。
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID, value = Dist.CLIENT)
public final class StratagemClientTick {

    private static boolean holdKeyWasDown;

    private StratagemClientTick() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        StratagemClientState.tickClient();
        StratagemClientState.tickBeacons();
        // 呼叫开始时自动把面板打开**一次**（之后关不关由玩家说了算）。
        //
        // ⚠️ 必须"只做一次"。旧版是无条件每 tick 都调 openPanel()，于是玩家手动关掉
        // 之后下一 tick 又被顶开 —— 面板看起来根本关不上（实测反馈
        // 「有时候战备栏关不上，我现在应该是按一下打开再按一下关上」）。
        StratagemPhase phaseNow = StratagemClientState.displayPhase();
        if (phaseNow == StratagemPhase.IDLE) {
            // 回到空闲 = 本次呼叫结束，复位开关，让下一次呼叫还能自动打开。
            StratagemClientState.resetAutoOpen();
        } else if (phaseNow == StratagemPhase.BEACON_ACTIVE
                || phaseNow == StratagemPhase.CALLING_IN
                || phaseNow == StratagemPhase.EXECUTING) {
            StratagemClientState.autoOpenPanelOnce();
        }
        ScreenShake.tick();

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null) {
            return;
        }

        updateAiming(minecraft);

        // while 而不是 if：客户端 tick 掉帧时一次点击可能入队多次，
        // 丢掉会让键位显得没反应（HD2WeaponsClient 里踩过同一个坑）。
        while (StratagemClient.TOGGLE_PANEL_MODE.consumeClick()) {
            com.myhd2.hd2weapons.config.HD2WeaponClientConfig.PanelOpenMode mode =
                    com.myhd2.hd2weapons.config.HD2WeaponClientConfig.toggle();
            minecraft.player.displayClientMessage(net.minecraft.network.chat.Component
                    .translatable("hd2weapons.stratagem.panel_mode", mode.name()), true);
        }
        boolean holdMode = com.myhd2.hd2weapons.config.HD2WeaponClientConfig.mode()
                == com.myhd2.hd2weapons.config.HD2WeaponClientConfig.PanelOpenMode.HOLD;
        if (holdMode) {
            while (StratagemClient.STRATAGEM_KEY.consumeClick()) {
                // Drain queued clicks in HOLD mode; press/release is tracked continuously below.
            }
            boolean down = minecraft.screen == null && StratagemClient.STRATAGEM_KEY.isDown();
            if (down && !holdKeyWasDown) {
                PacketDistributor.sendToServer(StratagemInputPayload.begin());
            } else if (!down && holdKeyWasDown
                    && StratagemClientState.phase() == StratagemPhase.INPUTTING) {
                PacketDistributor.sendToServer(StratagemInputPayload.abandon());
            }
            holdKeyWasDown = down;
        } else {
            holdKeyWasDown = false;
            while (StratagemClient.STRATAGEM_KEY.consumeClick()) {
                onStratagemKey();
            }
        }
        consumeDirection(StratagemClient.DIR_UP, StratagemDirection.UP);
        consumeDirection(StratagemClient.DIR_RIGHT, StratagemDirection.RIGHT);
        consumeDirection(StratagemClient.DIR_DOWN, StratagemDirection.DOWN);
        consumeDirection(StratagemClient.DIR_LEFT, StratagemDirection.LEFT);
    }

    // ------------------------------------------------------------------ 移动锁定

    /**
     * 输入战备指令时锁住移动 —— **只在方向键和移动键撞车的时候**。
     * <p>
     * <b>为什么需要这个。</b> 玩家可以把方向键绑到 WASD 上。那时候按 W 既是"往上输入一格"
     * 又是"往前走"，输入四个方向的码会把自己带出去老远。
     * <p>
     * <b>为什么不是无条件锁。</b> 默认绑定是方向键（↑↓←→），跟移动完全不冲突 ——
     * 那时候锁移动纯属添乱。所以只在"真的有键位重叠"时才锁。
     * <p>
     * <b>为什么用 {@code MovementInputUpdateEvent}。</b> 它是在
     * {@code LocalPlayer} 里 {@code input.tick(...)} **之后**触发的，
     * 这时候改 {@link Input} 的字段才有效。在 {@code ClientTickEvent} 里改是没用的 ——
     * 下一 tick 的 {@code input.tick()} 会重新按按键状态算一遍，把改动覆盖掉。
     */
    @SubscribeEvent
    public static void onMovementInput(
            net.neoforged.neoforge.client.event.MovementInputUpdateEvent event) {
        if (StratagemClientState.phase() != StratagemPhase.INPUTTING) {
            return;
        }
        if (!directionsShadowMovement()) {
            return;
        }
        net.minecraft.client.player.Input input = event.getInput();
        input.leftImpulse = 0.0F;
        input.forwardImpulse = 0.0F;
        input.up = false;
        input.down = false;
        input.left = false;
        input.right = false;
        input.jumping = false;
        Minecraft minecraft = Minecraft.getInstance();
        if (sharesAnyDirection(minecraft.options.keyShift)) {
            input.shiftKeyDown = false;
        }
    }

    private static boolean sharesAnyDirection(KeyMapping target) {
        return sharesKey(StratagemClient.DIR_UP, target)
                || sharesKey(StratagemClient.DIR_DOWN, target)
                || sharesKey(StratagemClient.DIR_LEFT, target)
                || sharesKey(StratagemClient.DIR_RIGHT, target);
    }

    /**
     * 有没有哪个战备方向键和移动键绑在同一个键上。
     * <p>
     * 比较的是 {@code KeyMapping.getKey()}（{@code InputConstants.Key}，带 {@code equals}），
     * 不是"按键名"—— 同一个物理键在键盘布局变化时名字可能一样但 keycode 不同。
     */
    private static boolean directionsShadowMovement() {
        return shadowsMovement(StratagemClient.DIR_UP)
                || shadowsMovement(StratagemClient.DIR_DOWN)
                || shadowsMovement(StratagemClient.DIR_LEFT)
                || shadowsMovement(StratagemClient.DIR_RIGHT);
    }

    /**
     * 这**一个**方向键是不是同时也是一个移动键。
     * <p>
     * 与 {@link #directionsShadowMovement()} 的区别：那个回答"这个玩家有没有冲突"，
     * 这个回答"我刚按下去的这一下有没有冲突"。闸门要的是后者 —— 玩家可能只把
     * {@code 下} 绑到了潜行，其余三个键干干净净，没理由连它们一起挡掉。
     */
    private static boolean shadowsMovement(KeyMapping mapping) {
        Minecraft minecraft = Minecraft.getInstance();
        return sharesKey(mapping, minecraft.options.keyUp)
                || sharesKey(mapping, minecraft.options.keyDown)
                || sharesKey(mapping, minecraft.options.keyLeft)
                || sharesKey(mapping, minecraft.options.keyRight)
                || sharesKey(mapping, minecraft.options.keyJump)
                || sharesKey(mapping, minecraft.options.keyShift);
    }

    private static boolean sharesKey(KeyMapping a, KeyMapping b) {
        return a.getKey().equals(b.getKey());
    }

    // ------------------------------------------------------------------ 鼠标

    /**
     * 拦下左键与右键 —— **只在手里拿着战备球的时候**。
     * <p>
     * 拿球的时候左键 = 丢出去、右键 = 瞄准；没拿球的时候一律放行，
     * 否则会影响到开枪、挖方块、用物品。
     */
    @SubscribeEvent
    public static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        if (!holdingBall()) {
            return;
        }
        if (event.isAttack()) {
            // 左键：丢出去。取消原版动作，否则会同时挥拳 / 打掉方块。
            event.setCanceled(true);
            // ⚠️ **光取消不够。** `handSwing` 的文档明写"无论事件是否被取消都生效"，
            // 默认 true —— 不关掉的话手会一直做挥击动作，看起来像原版拿剑砍。
            event.setSwingHand(false);
            PacketDistributor.sendToServer(StratagemInputPayload.throwBeacon());
            return;
        }
        if (event.isUseItem()) {
            // 右键：瞄准。不发包 —— 瞄准纯粹是本地表现。
            // 同样要关掉挥手，否则按住右键时物品会一直往前倒（实测反馈的那一条）。
            event.setCanceled(true);
            event.setSwingHand(false);
        }
    }

    /**
     * 手上是不是**一颗现在真的能投的**战备球。
     * <p>
     * ⚠️ **不能只看"主手是不是球"。** 服务端把球作废之后（冷却 / 次数 / 并发上限 /
     * 输入会话被复位），客户端手上可能还留着那颗球；而 {@link #onInteraction}
     * 会因此拦掉左键与右键 —— 玩家既打不了怪也挖不了方块，只能重连。
     * 实测反馈的「丢不出去」有一半是它。
     * <p>
     * 所以判据是"**服务端确认现在就该投**"，客户端缓存的那个阶段是唯一依据。
     */
    private static boolean holdingBall() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return false;
        }
        if (!minecraft.player.getMainHandItem().is(HD2WeaponItems.STRATAGEM_BALL.get())) {
            return false;
        }
        return StratagemClientState.phase() == StratagemPhase.READY_TO_THROW;
    }

    /**
     * 右键按住 = 瞄准；松开就退出。
     * <p>
     * <b>用 {@code keyUse.isDown()} 而不是拦截事件。</b>
     * {@code InteractionKeyMappingTriggered} 只在"按下的那一刻"触发，
     * 而瞄准是一个**持续状态**（按住期间一直显示弹道）。所以要每 tick 问一次键位状态。
     */
    private static void updateAiming(Minecraft minecraft) {
        boolean aiming = holdingBall()
                && minecraft.options.keyUse.isDown()
                && StratagemClientState.phase() == StratagemPhase.READY_TO_THROW;
        StratagemClientState.setAiming(aiming);
        StratagemClientState.updateAimPrediction();
        if (aiming) {
            emitAimMarker(minecraft);
        }
    }

    /**
     * 瞄准时画预测落点。
     * <p>
     * <b>用粒子而不是画线。</b> 画一条 3D 线要走 {@code RenderLevelStageEvent} 自己搭
     * 顶点缓冲；而"落点在哪"这件事用一小圈粒子标出来就够了，而且立刻就有。
     */
    private static void emitAimMarker(Minecraft minecraft) {
        Vec3 landing = StratagemClientState.aimLanding();
        if (landing == null || minecraft.level == null) {
            return;
        }
        // 落点：一圈火焰，直径 1.5 格。
        for (int i = 0; i < 8; i++) {
            double angle = i * Math.PI / 4.0D;
            minecraft.level.addParticle(ParticleTypes.FLAME,
                    landing.x + Math.cos(angle) * 0.75D,
                    landing.y + 0.08D,
                    landing.z + Math.sin(angle) * 0.75D,
                    0.0D, 0.0D, 0.0D);
        }
        minecraft.level.addParticle(ParticleTypes.END_ROD,
                landing.x, landing.y + 0.4D, landing.z, 0.0D, 0.02D, 0.0D);
    }

    // ------------------------------------------------------------------ 键位

    /**
     * 战备键。
     * <p>
     * <b>进行中的呼叫不在这里取消。</b> 信标已经扔出去之后再按一下键就把它撤了，
     * 会让"手滑按两下"变成"战备白扔"（HD2 里扔出去的战备也收不回来）。
     * 要中断一次已经投出的呼叫，用 {@code /hd2stratagem cancel}。
     * <p>
     * 拿球的时候 H 也能投 —— 保留它是为了"鼠标被占用 / 手柄"这类场景，
     * 主路径仍然是左键。
     */
    private static void onStratagemKey() {
        // **H 是一个明确的开关**：开着就关，关着就开。
        //
        // 旧版是按"当前阶段"分派的（INPUTTING→取消、READY→投出、其余→开始），
        // 于是有呼叫在天上时按 H 会被当成"开始新输入"，面板永远关不掉
        // （实测反馈「有时候战备栏关不上」）。
        //
        // 投出仍然有两条路：主路径是左键，H 只负责面板开关。
        boolean open = StratagemClientState.togglePanel();
        if (open) {
            PacketDistributor.sendToServer(StratagemInputPayload.begin());
            return;
        }
        // ⚠️ **关面板不能撤掉已经在天上的战备。**
        //
        // 旧版这里无条件发 cancel()，而服务端的 cancel() 会把**全部在飞呼叫**取消掉：
        // 信标被移除、已发射/待发射的炮弹全部变成"查不到呼叫"的孤儿（飞得出去、
        // 落地不引爆）。实测反馈「呼叫战备后按 H 把战备栏收起，放置的战备球会消失，
        // 这时好像会打不会爆炸的炮弹或者什么都不打」。
        //
        // **只有 INPUTTING 才需要通知服务端。** 那是唯一"服务端持有会话、且会锁住
        // 玩家移动"的阶段（见 onMovementInput）：面板关了但会话还开着，方向键绑在
        // WASD 上的玩家就会发现自己关不掉移动。其余阶段关面板纯粹是本地 UI 行为 ——
        // 特别是 READY_TO_THROW（球已经在手上）时**绝不能收球**，否则玩家想关个面板
        // 就把球弄没了。
        if (StratagemClientState.phase() == StratagemPhase.INPUTTING) {
            // ⚠️ **必须是 abandon 而不是 cancel。**
            //
            // `cancel` 会取消**全部在飞呼叫**（信标 + 炮弹），那是 `/hd2stratagem cancel`
            // 的语义。关面板只是想放弃这次输入，绝不能把已经投出去的战备撤掉 ——
            // 实测反馈：「把战备栏收起来战备球又消失了，炮弹也变成不会炸的了」。
            //
            // 上一版这里发的是 cancel，靠"只在 INPUTTING 才发"来回避；但 r16 让
            // 投出之后阶段就是 INPUTTING，回避条件当场失效，老 bug 原样复活。
            // 现在两个意图是两个动作，阶段怎么变都不会再撤到呼叫。
            PacketDistributor.sendToServer(StratagemInputPayload.abandon());
        }
    }

    /**
     * 方向键 → 发什么包。
     * <p>
     * <b>决策本身不在这里。</b> 它是一张纯函数表，在
     * {@link com.myhd2.hd2weapons.stratagem.StratagemReadiness#inputAction} ——
     * 那里零 MC 依赖，所以进得了 {@code tools/sim_stratagem.py} 的离线自测子集。
     * 这个类只负责"读客户端状态 → 执行"。
     * <p>
     * ⚠️ 之所以把决策搬出去：这块**已经错过两次**（一次闸门读原始 {@code phase}、
     * 一次 {@code displayPhase()} 只认 displayId 那一件的倒计时），而两次都只能靠实机试，
     * 因为原来的 {@code if + continue} 串在客户端类里。见 {@code FINAL REPORT} 附录 AA / AB。
     */
    private static void consumeDirection(KeyMapping mapping, StratagemDirection direction) {
        while (mapping.consumeClick()) {
            // ⚠️ **用 displayPhase()，不是 phase()。**
            //
            // 服务端在冷却期间**不下发任何东西**（禁止每 tick 同步冷却），
            // 所以客户端的**原始** phase 会一直停在 COOLDOWN —— 哪怕本地倒计时早就归零、
            // HUD 上写着"就绪"。displayPhase() 正是把"冷却已归零 / 清单里已经有别的能用了"
            // 折成 IDLE 的那个版本，也就是**玩家看到的那一个**（HUD 用的就是它）。
            //
            // **闸门和 HUD 必须读同一个值**，否则就会出现"看得见就绪、按不动"。
            boolean anyReady = StratagemClientState.anyReady();
            StratagemReadiness.InputAction action = StratagemReadiness.inputAction(
                    StratagemClientState.displayPhase(),
                    StratagemClientState.panelWanted(),
                    shadowsMovement(mapping),
                    anyReady);
            switch (action) {
                case DIRECTION -> {
                    // 本地先推进一格，让 HUD 跟手。服务端的下发会覆盖它。
                    StratagemClientState.optimisticAdvance();
                    PacketDistributor.sendToServer(
                            StratagemInputPayload.direction(direction.index()));
                }
                case BEGIN_AND_DIRECTION -> {
                    // 两个包按发送顺序到达，且都在服务端游戏线程上按序处理，
                    // 所以 begin() 先生效 —— 玩家这一下按键不会白按（它成为序列第 1 格）。
                    PacketDistributor.sendToServer(StratagemInputPayload.begin());
                    PacketDistributor.sendToServer(
                            StratagemInputPayload.direction(direction.index()));
                }
                case BEGIN -> PacketDistributor.sendToServer(StratagemInputPayload.begin());
                case NONE -> { }
            }
        }
    }

    /**
     * 相机角度：叠加震屏偏移。
     * <p>
     * 用 {@code ComputeCameraAngles} 而不是直接改 {@code player.setXRot} ——
     * 后者会真的改玩家的朝向（会被服务端同步、还会影响瞄准），
     * 而震屏应该只是**画面**在晃。
     */
    @SubscribeEvent
    public static void onCameraAngles(
            net.neoforged.neoforge.client.event.ViewportEvent.ComputeCameraAngles event) {
        if (!ScreenShake.active()) {
            return;
        }
        event.setYaw(event.getYaw() + ScreenShake.yawOffset());
        event.setPitch(event.getPitch() + ScreenShake.pitchOffset());
        event.setRoll(event.getRoll() + ScreenShake.rollOffset());
    }

    /**
     * 瞄准时把视野往前推一点 —— "像用望远镜一样把视角放大一点点"。
     * <p>
     * 用 {@code ComputeFov} 而不是改 {@code options.fov}：后者会写进玩家的设置文件，
     * 松手之后要么不还原、要么把玩家自己的 FOV 设置覆盖掉。
     * <p>
     * 缩放系数跟着 {@code aimProgress} 平滑过渡，所以松手是"慢慢推回来"。
     */
    @SubscribeEvent
    public static void onComputeFov(
            net.neoforged.neoforge.client.event.ViewportEvent.ComputeFov event) {
        if (!StratagemBallItemRenderer.zoomActive()) {
            return;
        }
        // **必须用插值版**：aimProgress 只在 tick 上更新（20Hz），而这里是每帧。
        // 读原值的话一秒只有 20 个台阶，画面就会一格一格地跳。
        float progress = StratagemClientState.aimProgress(
                StratagemClientState.framePartialTick());
        double scale = net.minecraft.util.Mth.lerp(progress, 1.0D,
                StratagemBallItemRenderer.AIM_FOV_SCALE);
        event.setFOV(event.getFOV() * scale);
    }

    /** 换服务器 / 重连时复位本地显示，避免把上一个服务器的状态画出来。 */
    @SubscribeEvent
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        holdKeyWasDown = false;
        StratagemClientState.reset();
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        holdKeyWasDown = false;
        StratagemClientState.reset();
    }
}
