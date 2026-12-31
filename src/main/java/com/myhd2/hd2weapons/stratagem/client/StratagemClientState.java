package com.myhd2.hd2weapons.stratagem.client;

import com.myhd2.hd2weapons.stratagem.StratagemPhase;
import com.myhd2.hd2weapons.stratagem.StratagemReadiness;
import com.myhd2.hd2weapons.stratagem.StratagemRejectReason;
import com.myhd2.hd2weapons.stratagem.network.StratagemImpactPayload;
import com.myhd2.hd2weapons.stratagem.network.StratagemLoadoutPayload;
import com.myhd2.hd2weapons.stratagem.network.StratagemStatePayload;
import com.myhd2.hd2weapons.stratagem.entity.StratagemBeaconEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 客户端的战备显示状态。
 * <p>
 * <b>这里没有 gameplay 权威。</b> 所有字段都是服务端最后一次下发的读数，
 * 加一个本地倒计时。它唯一的作用是让 HUD 能动 —— 呼叫成功与否、冷却有没有结束、
 * 落点在哪，全部由服务端决定。
 * <p>
 * <b>本地倒计时可能与服务端差一两 tick。</b> 这是刻意的取舍：要精确同步就得每 tick 发包，
 * 而明确禁止。差值的后果只是 HUD 上数字早/晚一帧，并且下一次请求被接受或
 * 被拒绝时客户端会拿到真值并立刻纠正。
 * <p>
 * <b>乐观进度。</b> 按下一个方向键时本地先把进度 +1，不等服务端回来。
 * 服务端的下一次下发会覆盖它（包括"你输错了"这种情况）。因此显示是快的，
 * 但一旦不一致，以服务端为准。
 */
public final class StratagemClientState {

    /** 错误提示显示多久（客户端 tick）。 */
    private static final int REASON_DISPLAY_TICKS = 40;
    /** 输错之后指令行抖多久。 */
    private static final int SHAKE_TICKS = 12;
    /**
     * 震屏的「半强度距离」（格）：这个距离上震动强度是近处的一半。
     * <p>
     * <b>为什么不用「半径 + 截断」。</b> 早先用的是 {@code clamp(1 - d/R, 0, 1)}
     * 且 {@code R = 48} —— 于是 48 格开外**完全没有震动**。
     * 实测反馈：「离爆炸点远了就完全没震动了」。
     * 现在换成反比曲线 {@code H / (H + d)}：**永远不会归零**、严格单调递减，
     * 正是「越近越大、越远越小」。
     */
    private static final double SHAKE_FALLOFF_HALF = 28.0D;
    /** 扫附近信标的半径（格）。光柱可以很远就看见，所以给得比较宽。 */
    private static final double BEACON_SCAN_RADIUS = 96.0D;
    /** 准星容差（格）：视线到光柱轴线的垂直距离小于它就算"对上了"。
     *  光柱只有 0.34 格宽，但按 0.34 判几乎对不上 —— 手感比像素精确重要。 */
    private static final double AIM_TOLERANCE = 1.6D;

    /** 预测弹道用的物理常数，**必须与服务端一致**（ThrowableProjectile 的默认值）。 */
    private static final double THROW_SPEED = 1.15D;
    private static final double DRAG = 0.99D;
    private static final double GRAVITY = 0.03D;
    /** 预测最多模拟多少 tick（8 秒）。够飞过任何合理的投掷距离。 */
    private static final int PREDICT_STEPS = 160;
    /** 客户端找驱逐舰的半径。它飞在 120 格高空，给宽一点。 */
    private static final double SHIP_SCAN_RADIUS = 512.0D;
    /**
     * 缓存下来的驱逐舰炮口位置。
     * <p>
     * <b>为什么要缓存。</b> 早先 {@code predictedFlightTicks()} 每次都现查一遍实体，
     * 而它是**每帧**被 HUD 调用的 —— 等于每帧做一次 1024 格的实体查询。
     * 那是「瞄准时卡」的另一个大头。现在改成每客户端 tick 更新一次（20Hz），
     * 渲染只读缓存。
     */
    private static Vec3 cachedShipOrigin;

    private static StratagemPhase phase = StratagemPhase.IDLE;
    private static String stratagemId = "";
    private static String sequence = "";
    private static int progressIndex;
    private static int durationTicks;
    private static int charges = -1;
    private static StratagemRejectReason reason = StratagemRejectReason.NONE;

    /** 本地 tick 计数，用于倒计时与错误提示的存活时间。 */
    private static int clientTicks;
    /** 收到 {@link #durationTicks} 的那一刻。 */
    private static int durationSetAt;
    /** 收到 {@link #reason} 的那一刻。 */
    private static int reasonSetAt = Integer.MIN_VALUE;
    /** 阶段最后一次变化的那一刻。 */
    private static int phaseSetAt;
    /** 自上一次服务端下发以来本地乐观推进的格数。 */
    private static int localAdvance;

    /** 装备清单（左侧面板）。服务端只在变化时下发。 */
    private static List<StratagemLoadoutPayload.Entry> loadout = List.of();
    /** 收到清单那一刻每个条目的剩余冷却。本地按 tick 递减，不靠服务端重发。 */
    private static int[] loadoutCooldown = new int[0];
    /** 收到清单的客户端 tick。 */
    private static int loadoutReceivedAt;

    /**
     * 战备 id → 进度 0..1，只装**正在跑**的那些。
     *
     * <p>按 id 而不是按下标：进度包是独立于清单来的，用下标就得假设两份东西的条目顺序永远一致，
     * 而清单在进度跑到一半时完全可能重发一次。
     *
     * <p>条目在收到 {@code active=false} 时移除，所以这个表的大小等于"当前有几件事在跑"，
     * 通常是 0 或 1。**不是**每件战备一个坑。
     */
    private static final java.util.Map<net.minecraft.resources.ResourceLocation, Float> progress =
            new java.util.HashMap<>();

    private StratagemClientState() {
    }

    /**
     * 战备栏里第 {@code index} 项要画的进度，0 表示没有进度条（画正常的指令码）。
     *
     * <p>找不到就返回 0 —— 与"跑完了"同一种画法，因为跑完之后那行本来就该回到指令码。
     */
    public static float loadoutProgress(int index) {
        if (index < 0 || index >= loadout.size()) {
            return 0.0F;
        }
        Float value = progress.get(loadout.get(index).key());
        return value == null ? 0.0F : value;
    }

    // ------------------------------------------------------------------ 输入

    /** 每客户端 tick 调用一次。 */
    public static void tickClient() {
        clientTicks++;
        // 瞄准过渡量：举起来要有点惯性，松手回位稍快一点。
        aimProgressO = aimProgress;
        aimProgress = Mth.clamp(aimProgress + (aiming ? AIM_IN_SPEED : -AIM_OUT_SPEED),
                0.0F, 1.0F);
    }

    /**
     * 瞄准过渡量 0..1。
     * <p>
     * <b>为什么要平滑。</b> 球的"举起来"和 FOV 的缩放都读这个值。直接 0/1 跳变的话，
     * 按一下右键画面会"啪"地一下切过去 —— 那是开关不是动作。
     */
    public static float aimProgress() {
        return aimProgress;
    }

    /**
     * 渲染用的瞄准过渡量 —— 在上一 tick 与当前 tick 之间按 {@code partialTick} 插值。
     * <p>
     * <b>凡是每帧算的东西都必须用这个重载</b>（FOV、手部变换），否则 20Hz 的台阶
     * 会直接变成画面上的抖动。只在 tick 里用的逻辑才读 {@link #aimProgress()}。
     */
    public static float aimProgress(float partialTick) {
        return Mth.lerp(Mth.clamp(partialTick, 0.0F, 1.0F), aimProgressO, aimProgress);
    }

    /** 当前帧的 partial tick（0..1）。{@code ComputeFov} 这类事件不提供，只能自己取。 */
    public static float framePartialTick() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null ? 1.0F
                : minecraft.getTimer().getGameTimeDeltaPartialTick(false);
    }

    /**
     * 附近炸了一下 —— 按距离衰减后触发震屏。
     * <p>
     * <b>为什么衰减放在客户端。</b> 服务端用一条半径包发给附近所有人，
     * 包里只有一个 {@code power}；"离多远"是每个客户端自己才知道的事。
     * 让服务端为每个人算一遍就得一人一包，不值得。
     * <p>
     * <b>衰减用反比而不是截断</b>：{@code H / (H + d)}。它永远大于 0，
     * 所以"远了就完全没感觉"不会再发生；同时严格单调递减，近处差距也拉得开
     * （0 格 = 1.0，28 格 = 0.5，84 格 = 0.25，168 格 = 0.14）。
     */
    public static void onImpact(StratagemImpactPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }
        double distance = minecraft.player.position().distanceTo(
                new net.minecraft.world.phys.Vec3(payload.x(), payload.y(), payload.z()));
        double falloff = SHAKE_FALLOFF_HALF / (SHAKE_FALLOFF_HALF + distance);
        ScreenShake.trigger((float) (payload.power() * falloff));
    }

    /**
     * 收到一条进度。装进表里等战备栏下一次绘制去读。
     *
     * <p><b>刻意不做平滑插值。</b> 服务端每 0.5 秒发一次，而进度条是一整条宽度乘一个系数 ——
     * 0.5 秒跳一格在 40 秒的条上是 1.25%，眼睛看不出来。加插值只会引入"条在动但事实已经停了"
     * 的那种假象，而那正是这个功能要消除的东西。
     */
    public static void onProgress(com.myhd2.hd2weapons.stratagem.network.StratagemProgressPayload payload) {
        if (payload == null || payload.stratagemId() == null) {
            return;
        }
        if (!payload.active()) {
            // 清除：上传被中断、完成、或玩家走开。移除而不是存 0，这样表的含义始终是
            // "现在有几件事在跑"。
            progress.remove(payload.stratagemId());
            return;
        }
        progress.put(payload.stratagemId(),
                Mth.clamp(payload.progress(), 0.0F, 1.0F));
    }

    /** 换服 / 断线时清空，否则上一局的进度条会留在新服的战备栏里。 */
    public static void clearProgress() {
        progress.clear();
    }

    /** 收到装备清单。 */
    public static void onLoadout(StratagemLoadoutPayload payload) {
        loadout = payload.entries();
        loadoutCooldown = new int[loadout.size()];
        for (int i = 0; i < loadout.size(); i++) {
            loadoutCooldown[i] = Math.max(0, loadout.get(i).cooldown());
        }
        loadoutReceivedAt = clientTicks;
    }

    /** 装备清单。 */
    public static List<StratagemLoadoutPayload.Entry> loadout() {
        return loadout;
    }

    /**
     * 第 {@code index} 项当前显示的剩余冷却（tick）。
     * <p>
     * 本地倒计时：服务端下发那一刻的值减去经过的客户端 tick。到 0 就显示成就绪，
     * 不等服务端再推一条 —— 那需要每 tick 同步（禁止）。
     */
    public static int loadoutCooldown(int index) {
        if (index < 0 || index >= loadoutCooldown.length) {
            return 0;
        }
        return Math.max(0, loadoutCooldown[index] - (clientTicks - loadoutReceivedAt));
    }

    /**
     * 面板上是不是**至少有一件战备现在就能用**（用本地倒计时判断）。
     * <p>
     * <b>为什么客户端需要这个判断。</b> 客户端从来不决定"这次呼叫会不会成功"，
     * 但它必须决定"这一次按键要不要发出去" —— 而"有没有东西可输入"这件事，
     * 服务端用的判据是 {@code freshCandidates(...).isEmpty()}，客户端手里的 loadout
     * 恰好带着同样的三个数（剩余闸门 tick / 剩余次数 / 次数上限），所以能照着答一遍。
     * 判据本身在 {@link StratagemReadiness#gateOpen}，那里是纯 JDK 的、进得了离线自测。
     * <p>
     * ⚠️ <b>不能拿阶段来回答这个问题。</b> 阶段是**一个字段**，同时装着
     * "玩家自己的输入会话"和"在飞呼叫的进度"两件事。三个战备接连投出之后，
     * 阶段会停在 {@code BEACON_ACTIVE}（投出时"还有别的在天上"）或
     * {@code COOLDOWN}（全部打完），这两种都不等于 {@code IDLE} ——
     * 可"精准已经冷却好了"这件事在阶段里**根本看不出来**。
     * <p>
     * 实测反馈：「丢了一个轨道精准然后又丢了 380 和轨道火，开着战备栏等精准
     * 冷却结束后还是打不了」。
     */
    public static boolean anyReady() {
        for (int i = 0; i < loadout.size(); i++) {
            StratagemLoadoutPayload.Entry entry = loadout.get(i);
            // The mission pool and its timer are informational. An attempted reinforce is
            // still dialed and thrown, with authority checked on landing and at resolution.
            if (entry.isReinforcement() || StratagemReadiness.gateOpen(
                    entry.maxCharges() < 0, loadoutCooldown(i), entry.charges())) {
                return true;
            }
        }
        return false;
    }

    /** 收到服务端的权威状态。 */
    public static void onState(StratagemStatePayload payload) {
        StratagemPhase previous = phase;
        phase = payload.phaseEnum();
        if (phase != previous) {
            phaseSetAt = clientTicks;
        }
        stratagemId = payload.stratagemId();
        sequence = payload.sequence();
        progressIndex = Math.max(0, payload.progressIndex());
        durationTicks = Math.max(0, payload.durationTicks());
        durationSetAt = clientTicks;
        charges = payload.charges();
        StratagemRejectReason incoming = payload.reasonEnum();
        if (incoming != StratagemRejectReason.NONE
                || activeReason() != StratagemRejectReason.NO_VALID_TARGET) {
            reason = incoming;
            reasonSetAt = clientTicks;
        }
        // 服务端的读数到了，本地的乐观推测作废。
        localAdvance = 0;
    }

    /** 换服务器 / 断线时复位。 */
    public static void reset() {
        aimTarget = null;
        beaconLandedAt.clear();
        phase = StratagemPhase.IDLE;
        stratagemId = "";
        sequence = "";
        progressIndex = 0;
        durationTicks = 0;
        charges = -1;
        reason = StratagemRejectReason.NONE;
        reasonSetAt = Integer.MIN_VALUE;
        localAdvance = 0;
        loadout = List.of();
        loadoutCooldown = new int[0];
        loadoutReceivedAt = clientTicks;
        ScreenShake.reset();
    }

    /** 本地乐观推进一格（发送方向键时调用）。 */
    public static void optimisticAdvance() {
        if (phase == StratagemPhase.INPUTTING) {
            localAdvance++;
        }
    }

    // ------------------------------------------------------------------ 读取

    public static StratagemPhase phase() {
        return phase;
    }

    /**
     * HUD 该显示成哪个阶段 —— **也就是输入闸门该读的那个值**（两者必须同一个）。
     * <p>
     * <b>唯一一处对服务端状态的"改写"。</b> 冷却的剩余时间是客户端本地倒计时的，
     * 倒到 0 之后服务端并不会主动推一条 IDLE 过来（它只在有请求时才回复，
     * 而且禁止每 tick 同步）。如果照原样显示，玩家会看到"冷却 0.0 秒"
     * 一直挂在屏幕上直到下一次按键。
     * <p>
     * 这不会让客户端变成权威：下一次请求照样要过服务端的可用性检查，
     * 万一本地倒计时偏早了，服务端会用 ON_COOLDOWN + 正确的剩余时间把它纠正回来。
     * <p>
     * ⚠️ <b>"就绪"的判据不止"倒计时归零"一条</b>（三个战备冷却长度不同时，
     * 那一件早就好了、读数还在倒最长的那件）。完整规则与两次踩坑记录见
     * {@link StratagemReadiness#displayed}。
     */
    public static StratagemPhase displayPhase() {
        return StratagemReadiness.displayed(phase, anyReady(), remainingDuration());
    }

    public static String stratagemId() {
        return stratagemId;
    }

    public static String sequence() {
        return sequence;
    }

    /** 服务端确认的进度。 */
    public static int progressIndex() {
        return progressIndex;
    }

    /** 显示用进度：服务端确认的 + 本地乐观的，且不超过序列长度。 */
    public static int displayIndex() {
        return Math.min(sequence.length(), progressIndex + localAdvance);
    }

    public static int charges() {
        return charges;
    }

    /** 当前阶段剩余时长（tick），本地倒计时。 */
    public static int remainingDuration() {
        if (durationTicks <= 0) {
            return 0;
        }
        return Math.max(0, durationTicks - (clientTicks - durationSetAt));
    }

    /** 最近一次拒绝原因；过期或为 NONE 时返回 {@link StratagemRejectReason#NONE}。 */
    public static StratagemRejectReason activeReason() {
        if (reason == StratagemRejectReason.NONE) {
            return StratagemRejectReason.NONE;
        }
        return clientTicks - reasonSetAt > REASON_DISPLAY_TICKS
                ? StratagemRejectReason.NONE : reason;
    }

    /** 距离最近一次拒绝过了多少客户端 tick。 */
    public static int reasonAge() {
        return clientTicks - reasonSetAt;
    }

    /**
     * 输入是不是刚刚输错了（用来画"全红 + 抖一下"）。
     * <p>
     * 只认 {@code WRONG_INPUT}：别的拒绝（冷却中、没装备）不该让指令行抖 ——
     * 那不是"你按错了"，抖一下会让人以为是自己手的问题。
     */
    public static boolean inputJustFailed() {
        return reason == StratagemRejectReason.WRONG_INPUT
                && reasonAge() < SHAKE_TICKS;
    }

    /** 抖动还剩几 tick（0 = 不抖）。 */
    public static int shakeTicks() {
        return inputJustFailed() ? Math.max(0, SHAKE_TICKS - reasonAge()) : 0;
    }

    /**
     * HUD 需不需要画。
     * <p>
     * 用 {@link #displayPhase()} 而不是原始 {@code phase}：冷却倒计时归零之后
     * 服务端不会再推状态，用原始值会让面板永久挂在屏幕上。
     */
    public static boolean visible() {
        return displayPhase() != StratagemPhase.IDLE
                || activeReason() != StratagemRejectReason.NONE;
    }

    /**
     * 玩家是否正在输入战备（输入会话中，或球已在手上待投）。
     * <p>
     * 与 {@link #visible()} 区分开：visible() 是"HUD 要不要画"，在呼叫在飞（CALLING_IN /
     * EXECUTING）时也为 true —— 拿它当"战备占用中"会在地图/手雷/飞扑里把所有按键拦死。
     */
    public static boolean inputting() {
        return phase == StratagemPhase.INPUTTING || phase == StratagemPhase.READY_TO_THROW;
    }

    /**
     * 左侧战备面板要不要展开。
     * <p>
     * <b>输入 / 就绪 / 呼叫进行中</b>全程展开；**冷却只在刚进入的那 4 秒**展开 ——
     * 冷却有 80 秒，一直摊着会把左边半个屏幕永久占掉。
     * 被拒绝时也展开一次，因为"为什么没反应"正是需要看清单的时刻。
     */
    /** H 键的开关动作。返回切换后是否打开。 */
    public static boolean togglePanel() {
        panelOpen = !panelOpen;
        return panelOpen;
    }

    /** 本次呼叫是否已经自动打开过面板。 */
    private static boolean autoOpened;

    /**
     * 呼叫开始时自动打开面板 —— **每次呼叫只做一次**。
     * <p>
     * 每 tick 都调的话，玩家手动关掉会被下一 tick 顶回来，看起来就是"面板关不上"。
     */
    public static void autoOpenPanelOnce() {
        if (!autoOpened) {
            autoOpened = true;
            panelOpen = true;
        }
    }

    /** 呼叫结束（回到 IDLE）时复位，让下一次呼叫还能自动打开。 */
    public static void resetAutoOpen() {
        autoOpened = false;
    }

    public static boolean panelOpen() {
        return panelOpen;
    }

    public static boolean panelWanted() {
        if (loadout.isEmpty()) {
            return false;
        }
        // 长按式：只有一直按住打开键才显示 —— 松手就该立刻关掉。
        if (com.myhd2.hd2weapons.config.HD2WeaponClientConfig.mode()
                == com.myhd2.hd2weapons.config.HD2WeaponClientConfig.PanelOpenMode.HOLD) {
            return StratagemClient.STRATAGEM_KEY.isDown();
        }
        // 点击式：完全由玩家的开关决定。
        if (!panelOpen) {
            return false;
        }
        // 已经打开了：一直显示，直到玩家自己按 H 关掉。
        return true;
    }

    // ------------------------------------------------------------------ 准星对准光柱

    /** 准星指着的那根光柱（没有 = null）。 */
    private static StratagemBeaconEntity aimTarget;
    /** 每个信标"客户端第一次看见它落地"的时刻，用来本地倒计时。key = entity id。 */
    private static final Map<Integer, Integer> beaconLandedAt = new HashMap<>();

    /**
     * 每个客户端 tick 扫一次附近的信标，决定准星指着哪一根。
     * <p>
     * <b>每 tick 一次而不是每帧一次。</b> 这是个 96 格半径的实体查询 ——
     * 按帧跑（144fps 就是 144 次/秒）纯属浪费，而"准星对上"这件事 20Hz 完全够。
     * <p>
     * <b>只认已落地的。</b> 落地之前没有光柱，也就没有"对准一根红线"这回事。
     */
    public static void tickBeacons() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            aimTarget = null;
            beaconLandedAt.clear();
            return;
        }
        List<StratagemBeaconEntity> beacons = minecraft.level.getEntitiesOfClass(
                StratagemBeaconEntity.class,
                minecraft.player.getBoundingBox().inflate(BEACON_SCAN_RADIUS));
        // 记录落地时刻；已经记录过的不动（putIfAbsent）。
        for (StratagemBeaconEntity beacon : beacons) {
            if (beacon.isLanded()) {
                beaconLandedAt.putIfAbsent(beacon.getId(), clientTicks);
            }
        }
        // 只保留还在的 —— 否则这张表会随着一次次呼叫慢慢长大。
        Set<Integer> alive = new HashSet<>();
        for (StratagemBeaconEntity beacon : beacons) {
            alive.add(beacon.getId());
        }
        beaconLandedAt.keySet().retainAll(alive);

        aimTarget = pickAimed(minecraft, beacons);
        refreshShipOrigin(minecraft);
    }

    /**
     * 每客户端 tick 刷新一次驱逐舰炮口位置。
     * <p>
     * 驱逐舰是静止的，所以这个缓存实际上几乎不变 —— 但区块卸载/加载会让它出现或消失，
     * 所以还是得定期看一眼，不能只在登录时取一次。
     */
    private static void refreshShipOrigin(Minecraft minecraft) {
        List<com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity> ships =
                minecraft.level.getEntitiesOfClass(
                        com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity.class,
                        minecraft.player.getBoundingBox().inflate(SHIP_SCAN_RADIUS));
        cachedShipOrigin = ships.isEmpty() ? null : ships.get(0).cannonPosition();
    }

    /**
     * 挑出准星指着的那个信标。
     * <p>
     * 判据是"视线到信标竖直轴线的垂直距离"，不是"视线命中实体包围盒" ——
     * 光柱有 120 格高、0.34 格宽，用实体包围盒去命中会几乎对不上。
     */
    private static StratagemBeaconEntity pickAimed(Minecraft minecraft,
                                                   List<StratagemBeaconEntity> beacons) {
        Vec3 eye = minecraft.player.getEyePosition(1.0F);
        Vec3 look = minecraft.player.getLookAngle();
        StratagemBeaconEntity best = null;
        double bestAlong = Double.MAX_VALUE;
        for (StratagemBeaconEntity beacon : beacons) {
            if (!beacon.isLanded()) {
                continue;
            }
            // 光柱是**竖直的无限长线**，所以判定要在**水平面内**做：
            // 量视线在 XZ 上的方向到「信标 XZ」这条射线的垂直距离。
            //
            // ⚠️ 旧版是「把信标放到眼睛高度、当成一个**点**去量 3D 距离」——
            // 玩家一抬头，视线往上走，到那个点的距离会暴涨，于是只有把准星压下去
            // （对着地面上的信标）才显示。实测反馈的「只有下面一部分准星移下去才会显示」
            // 就是这个。竖直线的判定必须与俯仰角无关。
            double lx = look.x;
            double lz = look.z;
            double flat = Math.sqrt(lx * lx + lz * lz);
            if (flat < 1.0E-4D) {
                // 垂直向上/向下看 —— 水平方向没有意义。
                continue;
            }
            lx /= flat;
            lz /= flat;
            double bx = beacon.getX() - eye.x;
            double bz = beacon.getZ() - eye.z;
            double along = bx * lx + bz * lz;
            if (along < 1.0D) {
                // 在背后或贴脸。
                continue;
            }
            // 二维叉积的绝对值 = 点到直线的距离。
            double perpendicular = Math.abs(bx * lz - bz * lx);
            if (perpendicular > AIM_TOLERANCE) {
                continue;
            }
            if (along < bestAlong) {
                bestAlong = along;
                best = beacon;
            }
        }
        return best;
    }

    /** 准星指着的光柱；没有就 null。 */
    public static StratagemBeaconEntity aimTarget() {
        return aimTarget;
    }

    // ------------------------------------------------------------------ 投掷瞄准

    /**
     * 面板是否被玩家**显式打开**（点击式）。
     * <p>
     * <b>为什么要一个显式标志。</b> 实测反馈「有时候战备栏关不上，我现在应该是
     * 按一下打开再按一下关上」。旧版面板的可见性**完全由服务端阶段驱动** ——
     * 只要有一次呼叫在天上（CALLING_IN），面板就一直摊着，按 H 也关不掉
     * （那时候按 H 会被当成"开始新输入"）。
     * <p>
     * 现在 H 是明确的开关：开 → 关 → 开。阶段只用来**自动打开**一次
     * （呼叫开始的时候让你看见倒计时），关不关由玩家说了算。
     */
    private static boolean panelOpen;

    /** 右键按住 = 瞄准中。 */
    private static boolean aiming;
    /** 瞄准过渡量 0..1（平滑后的 {@link #aiming}）。**只在客户端 tick 上更新（20Hz）**。 */
    private static float aimProgress;
    /**
     * 上一 tick 的 {@link #aimProgress}。
     * <p>
     * <b>为什么需要它。</b> {@code aimProgress} 是 tick 率（20Hz）的量，而 FOV 与手部变换
     * 是**每帧**算的（可能 144Hz）。直接读当前值的话，一秒里只有 20 个不同的数，
     * 画面就会一格一格地跳 —— 实测反馈的「瞄准时镜头放大时会有些卡」就是这个。
     * 渲染时用 {@link #aimProgress(float)} 在上一 tick 与当前 tick 之间插值即可。
     */
    private static float aimProgressO;
    /** 举起来 / 放下 的速度（每 tick）。 */
    private static final float AIM_IN_SPEED = 0.16F;
    private static final float AIM_OUT_SPEED = 0.22F;
    /** 预测落点；null = 没算出来 / 没在瞄。 */
    private static Vec3 aimLanding;

    public static boolean aiming() {
        return aiming;
    }

    public static Vec3 aimLanding() {
        return aimLanding;
    }

    /** 由输入层每 tick 设置。 */
    public static void setAiming(boolean value) {
        aiming = value;
        if (!value) {
            aimLanding = null;
        }
    }

    /**
     * 预测这颗球会落在哪。
     * <p>
     * <b>复刻的是服务端那一套物理，不是"视线与地面求交"。</b> 服务端的信标是
     * {@code ThrowableProjectile}：每 tick 先按当前速度做一次方块裁剪，然后
     * 速度乘 0.99、再减 0.03 重力、最后位移。这里逐步照抄，所以预测落点和
     * 真落点是同一个东西 —— 如果这里改成"视线打到哪就是哪"，两者会系统性偏差
     * （球是抛出去的，不是射出去的）。
     */
    public static void updateAimPrediction() {
        Minecraft minecraft = Minecraft.getInstance();
        if (!aiming || minecraft.level == null || minecraft.player == null) {
            aimLanding = null;
            return;
        }
        Vec3 pos = minecraft.player.getEyePosition(1.0F);
        Vec3 velocity = minecraft.player.getLookAngle().scale(THROW_SPEED);
        Vec3 landing = null;
        for (int step = 0; step < PREDICT_STEPS; step++) {
            Vec3 next = pos.add(velocity);
            net.minecraft.world.phys.BlockHitResult hit = minecraft.level.clip(
                    new net.minecraft.world.level.ClipContext(pos, next,
                            net.minecraft.world.level.ClipContext.Block.COLLIDER,
                            net.minecraft.world.level.ClipContext.Fluid.NONE,
                            minecraft.player));
            if (hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
                landing = hit.getLocation();
                break;
            }
            pos = next;
            velocity = velocity.scale(DRAG).add(0.0D, -GRAVITY, 0.0D);
        }
        aimLanding = landing;
    }

    /**
     * 现在这一投**预计多久到**（tick）—— 实时算的，随视角变化。
     * <p>
     * <b>为什么是实时的。</b> 飞行时间由"炮口到落点的距离"解出来，所以船在头顶时短、
     * 扔得远时长。瞄准的时候每帧重算，玩家能直接看到"往远处扔要等更久"。
     * <p>
     * 用的 {@link com.myhd2.hd2weapons.stratagem.StratagemBallistics} 与服务端
     * **是同一份代码** —— 客户端预测和服务端真值不会因为两套公式而系统性偏差。
     *
     * @return 预计飞行 tick；没在瞄 / 没落点返回 -1
     */
    public static double predictedFlightTicks() {
        if (!aiming || aimLanding == null) {
            return -1.0D;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return -1.0D;
        }
        // 读缓存，不现查实体 —— 这个方法是**每帧**被 HUD 调的（见 cachedShipOrigin 的注释）。
        Vec3 from = cachedShipOrigin != null
                ? cachedShipOrigin
                // 看不见船（太远 / 区块没加载）——按兜底高度估一个，别显示"未知"。
                : aimLanding.add(0.0D, 120.0D, 0.0D);
        return com.myhd2.hd2weapons.stratagem.StratagemBallistics
                .solveFlightTicks(from, aimLanding, 0);
    }

    /**
     * 准星指着的那根光柱还剩多少 tick 落地打击。
     *
     * @return 剩余 tick；没有目标或已经该炸了返回 -1
     */
    public static int aimTargetImpactTicks() {
        if (aimTarget == null) {
            return -1;
        }
        int total = aimTarget.impactTicks();
        if (total <= 0) {
            return -1;
        }
        int landedAt = beaconLandedAt.getOrDefault(aimTarget.getId(), clientTicks);
        return Math.max(0, total - (clientTicks - landedAt));
    }
}
