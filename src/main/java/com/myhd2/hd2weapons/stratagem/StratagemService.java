package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.combat.BlastEntity;
import com.myhd2.hd2weapons.combat.KillCredit;
import com.myhd2.hd2weapons.stratagem.entity.OrbitalShellEntity;
import com.myhd2.hd2weapons.stratagem.entity.StratagemBeaconEntity;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import com.myhd2.hd2weapons.stratagem.network.StratagemInputPayload;
import com.myhd2.hd2weapons.stratagem.network.StratagemLoadoutPayload;
import com.myhd2.hd2weapons.stratagem.network.StratagemNetworking;
import com.myhd2.hd2weapons.stratagem.network.StratagemStatePayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 战备的服务端权威。
 * <p>
 * <b>这个类里没有一个方法读客户端送来的数值。</b> 客户端能送来的只有
 * {@link StratagemInputPayload} 的两个字节：动作 + 方向编号。战备 id、落点、伤害、冷却
 * 全都在这里算 —— 不是"校验了客户端没篡改"，而是协议上就没有这些字段。
 * <p>
 * <b>流程与的校验清单逐条对应。</b> 每一次请求都会重新走一遍：
 * 玩家合法 → 战备已知且 enabled → 已装备 → 冷却/次数 → 序列 → 无冲突 activation。
 * 这些检查不是只在入口做一次：{@code READY_TO_THROW} 到投出之间还会再验一次，
 * 因为数据 reload 或冷却到期都可能改变答案。
 * <p>
 * <b>不用 {@code level.explode()}。</b> 载荷全部走 {@link BlastEntity}，
 * 因此穿甲、爆炸抗性、逐部位结算、击杀归因全部复用既有管
 * 而且地形破坏天然关闭 —— {@code BlastEntity} 从不碰方块。
 */
public final class StratagemService {
    private static final ResourceLocation REINFORCE_ID =
            ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "reinforce");
    private static final ResourceLocation BOUNDARY_SHELL_ID =
            ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "orbital_380mm_he_barrage");
    // Even a short flight leaves time to move clear of the standard impact radius.
    private static final int BOUNDARY_MIN_FLIGHT_TICKS = 60;

    /** 找超级驱逐舰的搜索半径。必须大于巡航高度（120）。 */

    /** 没有船时，炮弹从目标正上方这个高度打下来。 */
    private static final double FALLBACK_ALTITUDE = 120.0D;

    /**
     * 震屏包的发送半径。
     * <p>
     * <b>48 → 192。</b> 48 格的时候远处的玩家**根本收不到包**，所以客户端那条
     * 反比衰减根本没机会生效 —— 实测反馈「离爆炸点远了就完全没震动了」有它一半责任。
     * 现在包发到 192 格，剩下的交给客户端按距离连续衰减。
     */
    private static final double SHAKE_RADIUS = 192.0D;

    private StratagemService() {
    }

    // ------------------------------------------------------------------ 入口

    /** Fires one ship-owned 380 mm shell and returns its call ID, or null if launch failed. */
    public static UUID fireBoundaryPenalty(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        SuperDestroyerEntity ship = MissionDestroyerPresence.residentShip(level, player.getUUID());
        if (ship == null || MissionDestroyerPresence.awaitingMuzzle(level, player.getUUID())) {
            return null;
        }
        StratagemDefinition definition = StratagemRegistry.get(BOUNDARY_SHELL_ID);
        StratagemPayloadDefinition payload = definition == null
                ? null : StratagemRegistry.payload(definition.payloadId());
        if (payload == null || payload.kind() != StratagemPayloadDefinition.Kind.ORBITAL_BARRAGE) {
            return null;
        }

        var targetChunk = player.chunkPosition();
        if (level.getChunkSource().getChunkNow(targetChunk.x, targetChunk.z) == null) {
            return null;
        }
        Vec3 position = player.position();
        Vec3 aim = barrageTarget(level, position, 0.0F);
        Vec3 from = ship.cannonPosition();
        int flightTicks = (int) Math.round(StratagemBallistics.solveFlightTicks(from, aim, BOUNDARY_MIN_FLIGHT_TICKS));
        long now = StratagemRuntime.now();
        var call = new StratagemCall(UUID.randomUUID(), ship.getUUID(),
                definition, payload, level.dimension(), now, false);
        call.markLanded(now, aim.x, aim.y, aim.z);
        call.setPendingShells(1);
        call.setBarrageEndTick(now + flightTicks);
        StratagemRuntime.registerCall(call);
        boolean launched = false;
        try {
            OrbitalShellEntity shell = OrbitalShellEntity.launch(level, from, aim, flightTicks, call);
            launched = level.getEntity(shell.getId()) == shell;
            if (launched) call.addShellId(shell.getId());
            return launched ? call.callInstanceId() : null;
        } finally {
            if (!launched) StratagemRuntime.finishCall(call.callInstanceId(), false);
        }
    }

    /** True while the shell is in flight or its deferred damage is still settling. */
    public static boolean isBoundaryPenaltyPending(UUID callId) {
        return boundaryPenalty(callId) != null;
    }

    /** Discards an in-flight boundary shell. An impact that already started settles normally. */
    public static void cancelBoundaryPenalty(UUID callId) {
        StratagemCall call = boundaryPenalty(callId);
        if (call == null || call.executed()) return;

        StratagemRuntime.cancelCall(callId, "boundary penalty ended");
        ServerLevel level = StratagemRuntime.levelOf(call);
        if (level == null) return;
        for (int entityId : call.shellIds()) {
            if (level.getEntity(entityId) instanceof OrbitalShellEntity shell && callId.equals(shell.callInstanceId())) {
                shell.discard();
            }
        }
    }

    private static StratagemCall boundaryPenalty(UUID callId) {
        StratagemCall call = StratagemRuntime.call(callId);
        return call != null && !call.playerOwned() && BOUNDARY_SHELL_ID.equals(call.definition().id()) ? call : null;
    }

    /** 处理一个客户端意图。所有分支都在服务端主线程上。 */
    public static void handleInput(ServerPlayer player, StratagemInputPayload payload) {
        if (player == null || !player.isAlive() || player.isSpectator()) {
            return;
        }
        int action = payload.action();
        if (action < 0 || action > StratagemInputPayload.MAX_ACTION) {
            // 越界动作：静默丢弃。这不是玩法反馈，是畸形包 —— 回一条状态只会给刷屏一个放大器。
            HD2Weapons.logger().debug("[HD2Weapons] {} sent a malformed stratagem action {}",
                    player.getName().getString(), action);
            return;
        }
        StratagemPlayerState state = StratagemRuntime.state(player.getUUID());
        // ⚠️ ONE CLOCK. Every stratagem deadline - call lifetime, cooldowns, recharge, the
        // barrage schedule - is written and compared on StratagemRuntime.now() (the server's
        // overworld tick). See that method's note for what using the player's own dimension
        // clock here cost: in a mission world (game time starts at 0) every call was cancelled
        // on its first tick, and a cooldown started in one dimension read as expired in another.
        long now = StratagemRuntime.now();
        switch (action) {
            case StratagemInputPayload.ACTION_BEGIN -> begin(player, state, now);
            case StratagemInputPayload.ACTION_DIRECTION ->
                    direction(player, state, payload.direction(), now);
            case StratagemInputPayload.ACTION_THROW -> throwBeacon(player, state, now);
            case StratagemInputPayload.ACTION_CANCEL -> cancel(player, state, now);
            case StratagemInputPayload.ACTION_ABANDON -> abandonSession(player, state, now);
            default -> { }
        }
    }

    // ------------------------------------------------------------------ 输入

    /** 按下战备键：开始（或重开）一次输入会话。 */
    static void begin(ServerPlayer player, StratagemPlayerState state, long now) {
        // 只有在**输入会话还没结束**时才拒 —— 在飞的呼叫不挡新输入。
        // 实测反馈「可以同时放 380 和轨道精准」：旧版这里用 phase().hasActiveCall()，
        // 只要有一次呼叫在天上就再也开不了第二次。
        // 已经在输入中再按一次 H —— **重开，而不是拒绝**。
        // 旧版这里报 ALREADY_ACTIVE，实测反馈「有时候还是会说当前有一个战备在执行」：
        // 客户端按一下 H 想关面板，但它缓存的阶段和服务端不一致时就会走到这条分支。
        // 重开是幂等的，玩家感觉不到差别，也不会再冒出那句话。
        if (state.phase() == StratagemPhase.READY_TO_THROW) {
            // 已经凑齐序列了，再按一次键 = **放弃这一投、重开一次输入**。
            //
            // ⚠️ 旧版这里是 `send(NONE); return;`（注释写"直接当成功"），
            // 于是**球投不出去的时候玩家被彻底锁死**：
            //   · `begin()` 拒绝复位 → 面板打不开、换不了别的战备；
            //   · 手上那颗球又被 `throwBeacon` 判为不可用（冷却 / 次数 / 并发上限）；
            //   · 客户端还因为"主手是球"拦掉左键与右键 → 打不了怪、挖不了方块。
            // 实测反馈「丢不出去但也没法切换其他战备」。
            //
            // 重开是幂等的，而且顺手把球收回 —— 玩家随时有一条退路。
            StratagemRuntime.reclaimBall(player);
            state.clearTransient();
        }
        if (state.phase() == StratagemPhase.INPUTTING) {
            // 已经在输入中 —— 这次按键只是"把面板打开"，**不要重置已经输进去的那几格**。
            // 旧版会无条件 `beginSession()`（清空进度），于是"关掉面板看一眼再打开"
            // 就等于把半截码丢了。响应仍回 NONE，所以也不会再冒出 ALREADY_ACTIVE 那句话。
            send(player, state, now, StratagemRejectReason.NONE);
            return;
        }
        if (!state.canStartAnotherCall()) {
            // 名额满了 —— **先对齐一次再判**。
            //
            // 集合里可能留着"活动表里已经没有"的幽灵条目（外部 /kill、区块卸载、
            // 异常路径）。不先清一遍，玩家会看到"明明没有战备在执行，却说已有一次
            // 呼叫在进行中"（实测反馈）。
            //
            // 放在这里而不是每 tick 扫所有玩家：明确禁止全玩家扫描，
            // 而这里是**事件驱动**的（只在真的要拒绝时跑一次）。
            StratagemRuntime.pruneGhostCalls(state);
        }
        if (!state.canStartAnotherCall()) {
            send(player, state, now, StratagemRejectReason.ALREADY_ACTIVE);
            return;
        }
        List<StratagemDefinition> candidates = freshCandidates(state, now);
        if (state.equipped().isEmpty()) {
            send(player, state, now, StratagemRejectReason.NOT_EQUIPPED);
            return;
        }
        if (candidates.isEmpty()) {
            // 有装备但一个都用不了 —— 区分"在冷却"和"没次数"，否则玩家不知道该等还是该换。
            send(player, state, now, whyNothingUsable(state, now));
            return;
        }
        state.beginSession(candidates);
        state.setDisplayId(candidates.get(0).id());
        send(player, state, now, StratagemRejectReason.NONE);
    }

    /** A mission owner publishes a single bounded attempt/site/step token.
     * Do not cancel unrelated personal throws when walking past a terminal. */
    public static void objectiveTarget(ServerPlayer player,String next) {
        var state=StratagemRuntime.state(player.getUUID());
        if(java.util.Objects.equals(next,state.objectiveTarget()))return;
        state.target(next);
        var pending=state.pendingId()==null?null:StratagemRegistry.get(state.pendingId());
        if(pending!=null && pending.category()==StratagemDefinition.Category.OBJECTIVE
                || state.phase()==StratagemPhase.INPUTTING && state.candidates().stream()
                   .anyMatch(d->d.category()==StratagemDefinition.Category.OBJECTIVE))
            abandonSession(player,state,StratagemRuntime.now());
    }

    /** 一个方向输入。服务端自己维护进度与候选集。 */
    static void direction(ServerPlayer player, StratagemPlayerState state, int directionIndex,
                          long now) {
        if (state.phase() != StratagemPhase.INPUTTING) {
            send(player, state, now, StratagemRejectReason.NOT_INPUTTING);
            return;
        }
        StratagemDirection dir = StratagemDirection.byIndex(directionIndex);
        if (dir == null) {
            send(player, state, now, StratagemRejectReason.MALFORMED);
            return;
        }
        StratagemRejectReason reason =
                StratagemInputResolver.apply(state, dir, now, freshCandidates(state, now));
        if (reason == StratagemRejectReason.NONE
                && state.phase() == StratagemPhase.READY_TO_THROW) {
            StratagemDefinition ready = StratagemRegistry.get(state.pendingId());
            // The input half of "a mission stratagem only exists where it applies". The loadout half
            // is in sendLoadout, and both read the same predicate, so a player can never be shown an
            // option the server will refuse or refused an option they were shown.
            //
            // Without this, hiding the entry would be cosmetic: sequence matching walks every
            // equipped stratagem and does not consult the menu, so a player who knew the code could
            // still dial it from anywhere. That is exactly the menu/rule divergence the whole check
            // exists to prevent.
            if (ready != null && (!StratagemAvailability.isListed(player.getUUID(), ready)
                    || ready.category()==StratagemDefinition.Category.OBJECTIVE && !state.targetMatches())) {
                state.clearTransient();
                reason = StratagemRejectReason.NOT_AT_OBJECTIVE;
            } else if (ready != null && StratagemAvailability.isInProgress(player.getUUID(), ready)) {
                // Already running. Refused BEFORE anything is consumed.
                //
                // The cost of a SELF stratagem is applied inside `resolveSelf`, as soon as the
                // stratagem is usable - so without this check, dialling the upload code again while
                // the bar was moving would burn the charge and start the cooldown for an effect that
                // was already under way. The player asked not to be able to re-enter it; the wasted
                // charge is what makes that more than a UI preference.
                state.clearTransient();
                reason = StratagemRejectReason.ALREADY_ACTIVE;
            } else if (ready != null
                    && ready.targetingMode() == StratagemDefinition.TargetingMode.SELF) {
                // SELF：**这里就是终点**。没有球，也没有第二次按键 —— 见 resolveSelf。
                reason = resolveSelf(player, state, ready, now);
            } else {
                HD2Weapons.logger().info("[HD2Weapons] {} stratagem ready: {}",
                        player.getName().getString(), state.pendingId());
                if (!StratagemRuntime.issueBall(player)) {
                    StratagemRuntime.reclaimBall(player);
                    state.clearTransient();
                    reason = StratagemRejectReason.BALL_SLOT_FULL;
                }
            }
        }
        send(player, state, now, reason);
    }

    /**
     * {@link StratagemDefinition.TargetingMode#SELF} 的结算点：**序列走完就地生效，不投信标**。
     * <p>
     * <b>为什么这条路径必须存在，而不是"发一颗球让玩家往脚下丢"。</b>
     * HD2 里"上传数据"这类战备是**在终端上输入的指令**，不是投掷物：玩家输入完，
     * 上传就开始跑。用信标去表达它有两处对不上：① 玩家得对着自己脚下来一发，
     * ② 落点变成"客户端/玩家选的位置"，而上传的目标其实是**玩家站着的那台终端** ——
     * 那件事只有目标系统自己知道。所以 SELF 结算成"在呼叫者脚下生效 + 广播一条事件"，
     * 由订阅方（HD2Objectives）按**它自己的**半径规则决定有没有目标。
     * <p>
     * <b>顺序是刻意的</b>：先复验可用性（与 {@link #throwBeacon} 同一道，理由见那里），
     * 再记代价，再把会话收干净，最后才发事件与重开输入会话 ——
     * 这样即使订阅方抛异常，玩家的战备状态也已经是自洽的。
     * <p>
     * <b>不占并发名额。</b> {@code MAX_CONCURRENT_CALLS} 管的是"同时在飞的呼叫"，
     * 而 SELF 没有飞行阶段（也没有实体可查）。把它塞进活动表还会引出一个更糟的后果：
     * {@code StratagemRuntime.tick} 的兜底判据是"信标/炮弹还在不在"，
     * 一次没有实体的呼叫会被它当成"信标丢了"在寿命上限（2 分钟）时取消并记一条 warn。
     */
    static StratagemRejectReason resolveSelf(ServerPlayer player, StratagemPlayerState state,
                                             StratagemDefinition def, long now) {
        StratagemRejectReason why = state.usability(def, now);
        if (why != StratagemRejectReason.NONE) {
            state.clearTransient();
            return why;
        }
        StratagemPayloadDefinition payload = StratagemRegistry.payload(def.payloadId());
        if (payload == null) {
            state.clearTransient();
            return StratagemRejectReason.MALFORMED;
        }
        // 代价记在**生效那一刻** —— 与"冷却从扔出球开始算"是同一个道理。
        state.applyCallCost(def, now);
        String objectiveTarget=state.inputTarget();
        // 会话到此结束：没有球要收，也没有待投的目标。
        state.clearTransient();
        state.setDisplayId(def.id());
        // 没有在飞呼叫（SELF 是瞬时的），所以这里落到 COOLDOWN；
        // 别的战备还在天上时落到 CALLING_IN —— 与 finishCall 的判据同一套。
        state.setCallPhase(state.activeCallCount() > 0
                ? StratagemPhase.CALLING_IN : StratagemPhase.COOLDOWN);

        if (payload.kind() != StratagemPayloadDefinition.Kind.UTILITY) {
            // 有实际效果的载荷：在脚下结算一次。**UTILITY 是刻意无效果的**
            // （见 Kind.UTILITY），除了下面那条事件之外什么都不做。
            impactAtFeet(player, def, payload, now);
        }
        postSelfCall(player, def, now,objectiveTarget);
        // 2026-12-18：与 spawnBeacon 同理，不再重开输入会话（phase 停在 CALLING_IN/COOLDOWN，
        // 面板开着时按方向键会走 BEGIN_AND_DIRECTION 重新开始）。
        HD2Weapons.logger().info(
                "[HD2Weapons] {} resolved a SELF stratagem at their feet: {} ({}) "
                        + "payload={} charges/cooldown applied",
                player.getName().getString(), def.id(), def.targetingMode(), payload.kind());
        return StratagemRejectReason.NONE;
    }

    /**
     * 在呼叫者脚下打一次载荷。
     * <p>
     * 走的是与轨道打击**同一条**管线（{@link #armPayload}）：穿甲、逐部位结算、击杀归因、
     * 音效、闪光全部复用，这里没有第二套伤害实现。
     * <p>
     * ⚠️ {@code StratagemCall} 只在这里**局部**造一个，<b>不登记进活动表</b> ——
     * 见 {@link #resolveSelf} 里关于"没有实体可查"的说明。
     */
    private static void impactAtFeet(ServerPlayer player, StratagemDefinition def,
                                     StratagemPayloadDefinition payload, long now) {
        ServerLevel level = player.serverLevel();
        StratagemCall call = new StratagemCall(UUID.randomUUID(), player.getUUID(), def, payload,
                level.dimension(), now);
        Vec3 at = player.position();
        HD2Weapons.logger().info(
                "[HD2Weapons] SELF payload {} detonates at its caller's feet "
                        + "({} {} {}) - direct={} blast={}@{} AP{}",
                payload.id(), String.format("%.2f", at.x), String.format("%.2f", at.y),
                String.format("%.2f", at.z),
                payload.hasDirect() ? String.format("%.0f", payload.directDamage()) : "off",
                String.format("%.0f", payload.explosionDamage()),
                String.format("%.1f", payload.explosionRadius()), payload.explosionPenetration());
        armPayload(call, level, at);
    }

    /**
     * 把"SELF 战备在某人脚下生效了"这件事发到 NeoForge 游戏总线上（见
     * {@link StratagemSelfCallEvent}：它是**请求**，不是授权）。
     * <p>
     * <b>订阅方抛异常不能把结算带走。</b> 事件已经发生了、代价也已经记了 ——
     * 一个坏掉的订阅方只该让那件事"没人接"，不该让玩家的战备状态半途而废。
     */
    private static void postSelfCall(ServerPlayer player, StratagemDefinition def, long now,String objectiveTarget) {
        try {
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new StratagemSelfCallEvent(
                    player, def.id(), player.serverLevel().dimension().location().toString(),
                    player.getX(), player.getY(), player.getZ(), now,objectiveTarget));
        } catch (RuntimeException e) {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] a StratagemSelfCallEvent listener threw for {}: {}",
                    def.id(), e.toString());
        }
    }

    /**
     * 投出失败 —— **收回手上的球**，复位会话，并把原因下发。
     * <p>
     * <b>为什么必须收球，而不是只 {@code clearTransient()}。</b>
     * 客户端在"主手是战备球"的时候会拦掉左键与右键
     * （见 {@code StratagemClientTick.onInteraction}：左键 = 投出、右键 = 瞄准）。
     * 所以一个**服务端已经不认**的球留在手上，玩家就既打不了怪也挖不了方块 ——
     * 这不是"战备用不了"，这是整个角色被锁住。
     * 实测反馈的「丢不出去」有一半是它。
     */
    private static void abortThrow(ServerPlayer player, StratagemPlayerState state, long now,
                                   StratagemRejectReason reason) {
        StratagemRuntime.reclaimBall(player);
        state.clearTransient();
        send(player, state, now, reason);
    }

    /**
     * Drop and arm a held stratagem ball in place when the player dies or enters ragdoll.
     * Works for all stratagem types (orbital barrages, support equipment pods, resupply, reinforce).
     *
     * @return true if a live beacon was dropped and armed
     */
    public static boolean dropHeldBeacon(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        StratagemPlayerState state = StratagemRuntime.peek(player.getUUID());
        if (state == null || state.phase() != StratagemPhase.READY_TO_THROW || state.pendingId() == null
                || !StratagemRuntime.holdingIssuedBall(player)) {
            return false;
        }
        long now = StratagemRuntime.now();
        StratagemDefinition def = StratagemRegistry.get(state.pendingId());
        if (def == null) {
            return false;
        }
        if (state.usability(def, now) != StratagemRejectReason.NONE) {
            return false;
        }
        StratagemPayloadDefinition payload = StratagemRegistry.payload(def.payloadId());
        if (payload == null) {
            return false;
        }
        spawnBeacon(player, state, def, payload, now, true);
        return true;
    }

    /** 投出信标。 */
    static void throwBeacon(ServerPlayer player, StratagemPlayerState state, long now) {
        if (state.phase() != StratagemPhase.READY_TO_THROW || state.pendingId() == null
                || !StratagemRuntime.holdingIssuedBall(player)) {
            // 手上可能还攥着一颗过期作废的球 —— 一律收掉（见 abortThrow）。
            abortThrow(player, state, now, StratagemRejectReason.NOT_READY_TO_THROW);
            return;
        }
        StratagemDefinition def = StratagemRegistry.get(state.pendingId());
        if (def == null) {
            abortThrow(player, state, now, StratagemRejectReason.UNKNOWN_STRATAGEM);
            return;
        }
        // READY_TO_THROW 到真正投出之间会再验一次。不是多余的：输入完成到玩家按下第二次键
        // 之间可能过了几秒，期间这个战备可能被另一次呼叫（例如调试命令）打进冷却，
        // 或者数据 reload 把它改成了 enabled=false。
        StratagemRejectReason why = state.usability(def, now);
        if (why != StratagemRejectReason.NONE) {
            abortThrow(player, state, now, why);
            return;
        }
        StratagemPayloadDefinition payload = StratagemRegistry.payload(def.payloadId());
        if (payload == null) {
            abortThrow(player, state, now, StratagemRejectReason.MALFORMED);
            return;
        }
        spawnBeacon(player, state, def, payload, now);
    }

    /**
     * 放弃**输入会话**（客户端关面板）。
     * <p>
     * ⚠️⚠️ <b>绝不碰在飞的呼叫。</b> 这是"关面板不能撤战备"（附录 P.1）
     * 在**服务端一侧**的落实。
     * <p>
     * 上一版客户端靠"只在 {@code INPUTTING} 才发 cancel"来回避，而服务端没有区分 ——
     * 于是 r16 加了"投出之后自动重开输入会话"之后，投出后阶段变成 {@code INPUTTING}，
     * 关面板又发出了 {@code cancel}，把刚投出去的呼叫连同炮弹一起撤了
     * （实测反馈：「把战备栏收起来战备球又消失了，炮弹也变成不会炸的了」）。
     * <p>
     * <b>教训</b>：靠"客户端在某个阶段不发"来保护服务端，等于把不变式放在一个
     * **会漂的条件**上。真正的修法是把两个意图拆成两个动作
     * （见 {@code StratagemInputPayload.ACTION_ABANDON}）。
     */
    static void abandonSession(ServerPlayer player, StratagemPlayerState state, long now) {
        // 手上那颗球作废（会话都没了，它投不出去）。
        StratagemRuntime.reclaimBall(player);
        // clearTransient 会把阶段落到 IDLE，或"还有呼叫在天上"时的 CALLING_IN —— 正确：
        // 关掉面板之后玩家仍然应该看到"打击进行中"。
        state.clearTransient();
        send(player, state, now, StratagemRejectReason.NONE);
    }

    /**
     * 取消：清会话 / 摘信标 / 结束 call。<b>不触发冷却</b>
     * （理由见 {@code StratagemRuntime.cancelCall}）。
     * <p>
     * ⚠️ <b>这是"取消全部在飞呼叫"的语义，只给 {@code /hd2stratagem cancel} 用。</b>
     * 关面板请走 {@link #abandonSession} —— 两件事必须分开，见那里的注释。
     */
    static void cancel(ServerPlayer player, StratagemPlayerState state, long now) {
        // 取消**全部**在飞呼叫 —— 允许多个并存之后，只取消一个会留下别的在天上。
        for (UUID activeCall : java.util.List.copyOf(state.activeCallIds())) {
            StratagemCall call = StratagemRuntime.cancelCall(activeCall, "cancelled by owner");
            if (call != null) {
                // 代价是投出时扣的 —— 取消要退回去，否则"取消不掉冷却"这条
                // 明确的设计决定（误投一次不该被罚）就名存实亡了。
                state.refundCallCost(call.definition(), now);
                HD2Weapons.logger().info("[HD2Weapons] {} cancelled stratagem call {} ({})",
                        player.getName().getString(), call.callInstanceId(), call.definition().id());
            }
            // ⚠️⚠️ **必须把 id 从玩家状态里摘掉。**
            //
            // `StratagemRuntime.cancelCall` 只负责从**全局活动表**移除 —— 它不知道
            // 这次呼叫是谁的。旧版这里不摘，于是 `activeCallIds` 里留下一条**幽灵**：
            //
            //   1) `state.clearTransient()` 见到集合非空 → 阶段被置成 `CALLING_IN`
            //      而不是 `IDLE`（见 StratagemPlayerState.clearTransient）；
            //   2) 客户端 `displayPhase()` 因此永远停在 CALLING_IN → 每 tick 自动把
            //      面板顶开（旧版那条无条件的 openPanel()）；
            //   3) 玩家再按 H，`togglePanel()` 返回 **false**（面板本来就是开的），
            //      于是只发 `cancel()` 不发 `begin()` —— **再也进不了 INPUTTING**。
            //
            // 实测反馈的「再开战备界面也放不了其他战备，重进服务器才能恢复」就是这个：
            // 重进服务器会把整条玩家记录删掉（`forgetPlayer`），所以只有那样才恢复。
            state.removeActiveCall(activeCall);
        }
        StratagemRuntime.reclaimBall(player);
        state.clearTransient();
        send(player, state, now, StratagemRejectReason.NONE);
    }

    // ------------------------------------------------------------------ 调试强制调用

    /**
     * {@code /hd2stratagem call <id>} 的实现。
     * <p>
     * <b>绕过输入、装备与冷却检查</b>，但产出的仍然是一次完全正常的权威 call
     * （真的投信标、真的走延迟、真的进冷却），因此它可以用来验证整条链路，
     * 而不是只验证"命令能打印一行字"。
     * <p>
     * 调用方必须已经把 {@code DEBUG OVERRIDE} 打出去 —— 见 {@code StratagemCommand}。
     *
     * @return 是否成功发起了呼叫
     */
    public static boolean debugForceCall(ServerPlayer player, StratagemDefinition def) {
        if (player == null || def == null) {
            return false;
        }
        StratagemPlayerState state = StratagemRuntime.state(player.getUUID());
        // ⚠️ ONE CLOCK - see the note in onInput().
        long now = StratagemRuntime.now();
        // 同 begin()：在飞的呼叫不挡调试强制呼叫，但要受并发上限约束。
        if (!state.canStartAnotherCall()) {
            StratagemRuntime.pruneGhostCalls(state);
        }
        if (!state.canStartAnotherCall()) {
            send(player, state, now, StratagemRejectReason.ALREADY_ACTIVE);
            return false;
        }
        StratagemPayloadDefinition payload = StratagemRegistry.payload(def.payloadId());
        if (payload == null) {
            send(player, state, now, StratagemRejectReason.MALFORMED);
            return false;
        }
        // 强制装备：否则后续状态下发里读不到 charges，HUD 会显示成"没有次数"。
        state.equip(def);
        state.markReady(def.id());
        state.setDisplayId(def.id());
        if (def.targetingMode() == StratagemDefinition.TargetingMode.SELF) {
            // 走与正常**同一个**结算点。调试杠杆要是自己另走一条路，
            // 它验证的就不是玩法，而是"命令能打印一行字"。
            StratagemRejectReason why = resolveSelf(player, state, def, now);
            send(player, state, now, why);
            return why == StratagemRejectReason.NONE;
        }
        spawnBeacon(player, state, def, payload, now);
        return true;
    }

    // ------------------------------------------------------------------ 信标回调

    /**
     * 信标落地。由 {@link StratagemBeaconEntity} 在服务端调用。
     * <p>
     * <b>这里做的是"从超级驱逐舰打出一发炮弹"。</b> 飞行时间 = 定义的 call-in 时间，
     * 所以 HUD 上的倒计时就是这一发炮弹的剩余飞行时间，不存在两套各走各的计时器。
     * <p>
     * 打出去之后，载荷由 {@link #onShellImpact} 触发 —— 信标自己不再引爆。
     *
     * @return 打击生效前还要等多少 tick（信标用这个决定自己什么时候消失）
     */
    public static int onBeaconLanded(StratagemBeaconEntity beacon) {
        StratagemCall call = StratagemRuntime.call(beacon.callInstanceId());
        if (call == null) {
            // 已经被取消。信标会自己走完滞留时间然后消失。
            return 0;
        }
        // ⚠️ ONE CLOCK. See the header note on StratagemRuntime.now().
        long now = StratagemRuntime.now();
        ServerLevel level = beacon.level() instanceof ServerLevel serverLevel
                ? serverLevel : null;
        if (level == null) {
            StratagemRuntime.finishCall(call.callInstanceId(), false);
            return 0;
        }

        Vec3 target = beacon.position();

        // a thrown UTILITY resolves at the beacon's server-authoritative landing
        // point after its call-in delay. It intentionally never creates OrbitalShellEntity and
        // never reaches armPayload/BlastEntity.
        if (call.payload().kind() == StratagemPayloadDefinition.Kind.UTILITY) {
            var landing = new StratagemUtilityLandingEvent(call.definition().id(), call.ownerId(), level, call.callInstanceId(),target);
            try {
                NeoForge.EVENT_BUS.post(landing);
            } catch (RuntimeException e) {
                HD2Weapons.logger().warn("[HD2Weapons] utility landing rejected for {}",
                        call.definition().id(), e);
                landing.reject(StratagemRejectReason.NO_VALID_TARGET);
            }
            if (landing.rejection() != StratagemRejectReason.NONE) {
                beacon.discard();
                finishCall(call, landing.rejection());
                return 0;
            }
            int waitTicks = Math.max(0, call.definition().callInTicks())
                    + Math.max(0, call.payload().delayTicks());
            if (!call.markLanded(now, target.x, target.y, target.z)) {
                return Math.max(0, (int) Math.min(Integer.MAX_VALUE,
                        call.executeAtTick() - now));
            }
            StratagemPlayerState utilityState = StratagemRuntime.peek(call.ownerId());
            if (utilityState != null && utilityState.hasActiveCall(call.callInstanceId())) {
                utilityState.setCallPhase(StratagemPhase.CALLING_IN);
            }
            ServerPlayer utilityOwner = onlineOwner(call);
            if (utilityOwner != null && utilityState != null) {
                send(utilityOwner, utilityState, now, StratagemRejectReason.NONE, waitTicks);
            }
            HD2Weapons.logger().info(
                    "[HD2Weapons] UTILITY beacon landed: call={} {} at ({}, {}, {}), "
                            + "resolve in {} tick(s), no orbital shell",
                    call.callInstanceId(), call.definition().id(),
                    String.format("%.2f", target.x), String.format("%.2f", target.y),
                    String.format("%.2f", target.z), waitTicks);
            return waitTicks;
        }

        Vec3 from = launchOrigin(level, call, target);
        if (from == null) {
            beacon.discard();
            finishCall(call, StratagemRejectReason.NO_VALID_TARGET);
            return 0;
        }
        // **飞行时间由距离解出来**，不是常数：船在头顶约 1.7 秒，三百格外约 5 秒。
        // 定义里的 callInTimeTicks 退化成**下限**，用来保住 HD2 那种"有延迟"的节奏感。
        int floorTicks = Math.max(0, call.definition().callInTicks())
                + Math.max(0, call.payload().delayTicks());
        int flightTicks = (int) Math.round(
                com.myhd2.hd2weapons.stratagem.StratagemBallistics
                        .solveFlightTicks(from, target, floorTicks));
        if (!call.markLanded(now, target.x, target.y, target.z)) {
            // 重复落地判定：只认第一次。
            return flightTicks;
        }

        // 单发 or 弹幕。弹幕的每一发都是一颗**真炮弹**（复用 OrbitalShellEntity），
        // 所以抛物线、烟拖尾、落点光柱、震屏、音效全部自动继承 ——
        // 不是「一个爆炸重复播 15 次」。
        //
        // **分波**（实测反馈「380 是有好几轮的」）：每一波各自到点才发射。
        // 第一版是 15 发同时发射、只错开到达时间 —— 那样 15 发会被拉成一串，
        // 看起来像一条线（实测反馈的「炮弹之间有一条线连着他们」）。
        int shellCount = Math.max(1, call.payload().shellCount());
        int waves = Math.max(1, call.payload().barrageWaves());
        float spread = call.payload().barrageSpread();
        int inWaveStagger = Math.max(0, call.payload().barrageIntervalTicks());
        int waveInterval = Math.max(0, call.payload().barrageWaveIntervalTicks());
        call.setPendingShells(shellCount);
        int firstShellId = -1;
        int lastArrival = flightTicks;
        for (int w = 0; w < waves; w++) {
            java.util.List<StratagemBarrage.Shot> shots = new java.util.ArrayList<>();
            int waveFirst = w * shellCount / waves;
            int waveLast = (w + 1) * shellCount / waves;
            // ⚠️ **每一波用同一个飞行时间。**
            //
            // 旧版这里是 `flightTicks + w * waveInterval` —— 但波次偏移已经通过
            // `fireAtTick = now + w * waveInterval` 生效过一次了，再加一次就是**双算**：
            // 第 w 波实际到达 = w*90(发射) + (169 + w*90)(飞行) = 169 + 180w。
            // 而 lastArrival 只按 169 + 90w 算 → 信标比真实落地**早 90~360 tick** 消失，
            // 实测反馈的「380 最后 3 轮战备球就没了」就是这个。
            int waveFlight = Math.min(
                    com.myhd2.hd2weapons.stratagem.StratagemBallistics.MAX_FLIGHT_TICKS,
                    flightTicks);
            for (int i = waveFirst; i < waveLast; i++) {
                // **波内不是同时落地**（实测反馈）。两件事都加：
                //   1) 落点在网格点附近**随机散布**（HD2 的 380mm 本来就是
                //      "incredibly inaccurate, randomly placed over a large area"）；
                //   2) 每发的飞行时间按 inWaveStagger 依次错开，再叠一点随机。
                Vec3 aim = barrageTarget(level, target, spread);
                int indexInWave = i - waveFirst;
                int jitter = level.getRandom().nextInt(Math.max(1, inWaveStagger / 2 + 1));
                int shotFlight = (int) Math.min(
                        com.myhd2.hd2weapons.stratagem.StratagemBallistics.MAX_FLIGHT_TICKS,
                        (long) waveFlight + (long) indexInWave * inWaveStagger + jitter);
                shots.add(new StratagemBarrage.Shot(aim, shotFlight));
                // 到达时间 = **发射时刻**（w * waveInterval）+ 飞行时间。
                lastArrival = Math.max(lastArrival, (int) Math.min(Integer.MAX_VALUE,
                        (long) w * waveInterval + shotFlight));
            }
            StratagemBarrage.schedule(call.callInstanceId(), level, shots,
                    now + (long) w * waveInterval);
        }
        call.setShellEntityId(firstShellId);
        // 弹幕结束时刻 —— 第一发落地之后 HUD 要显示"正在进行 + 剩余秒数"，
        // 靠它算剩余（实测反馈「第一轮落下后显示应该改成正在进行和倒计时」）。
        call.setBarrageEndTick(now + lastArrival);

        HD2Weapons.logger().info(
                "[HD2Weapons] stratagem beacon landed: call={} {} at ({}, {}, {}) - {} shell(s) "
                        + "inbound (first id {}, spread {}), first impact in {} tick(s)",
                call.callInstanceId(), call.definition().id(),
                String.format("%.2f", target.x), String.format("%.2f", target.y),
                String.format("%.2f", target.z), shellCount, firstShellId,
                String.format("%.1f", spread), flightTicks);

        StratagemPlayerState state = StratagemRuntime.peek(call.ownerId());
        if (state != null && state.hasActiveCall(call.callInstanceId())) {
            // setCallPhase：玩家可能已经凑好下一个战备的码（球在手上），别顶掉它。
            state.setCallPhase(StratagemPhase.CALLING_IN);
        }
        ServerPlayer owner = onlineOwner(call);
        if (owner != null && state != null) {
            // 倒计时用**最后一发**的落地时间 —— 弹幕期间面板要一直倒数，
            // 用第一发的值会在第一波落地后就归零。
            send(owner, state, now, StratagemRejectReason.NONE, lastArrival);
        }
        return lastArrival;
    }

    /** 贴地探测往上找多少格。 */
    private static final int GROUND_PROBE_UP = 24;
    /** 贴地探测往下找多少格。够覆盖「信标放在塔顶、地面在几十格以下」这种情况。 */
    private static final int GROUND_PROBE_DOWN = 96;

    /**
     * 弹幕一发的落点：**信标周围一个圆内的随机点，并且贴到地面**。
     * <p>
     * <b>为什么不是网格。</b> 旧版是 3 列 × 若干行的网格，而且每一波正好取一行 ——
     * 于是**每一波的三发落在一条直线上**。实测反馈「380 的散步好像全都是竖着一条的，
     * 应该是在一个圆内」。现在每发独立取点，整体落在一个圆盘内。
     * <p>
     * <b>为什么用 {@code sqrt(rand)}。</b> 均匀圆盘采样要极坐标 + 半径开方：
     * 直接对半径取均匀分布会让**圆心附近过密**（面积随半径平方增长），
     * 开方之后才是面积均匀。HD2 的 380mm 官方描述本来就是
     * "incredibly inaccurate, randomly placed over a large area"。
     * <p>
     * <b>为什么必须贴地。</b> 旧版所有落点都用**信标的 Y**。信标放在高处（塔顶 / 山顶）
     * 而周围是低地时，炮弹会飞到信标那个高度、发现那儿没地面，然后触发
     * {@code overshot} 兜底在**半空中**炸掉 —— 实测反馈「如果在高点放战备球炮弹不会
     * 落到地面，它们落到和战备同一水平面自己就炸了」。
     * 现在每个落点自己打一条竖直探测，取真正的地面高度。
     *
     * @param spread 散布半径（格）；&le; 0 表示不散，只做贴地
     */
    private static Vec3 barrageTarget(ServerLevel level, Vec3 beacon, float spread) {
        double x = beacon.x;
        double z = beacon.z;
        if (spread > 0.0F) {
            var random = level.getRandom();
            double angle = random.nextDouble() * Math.PI * 2.0D;
            double r = Math.sqrt(random.nextDouble()) * spread;
            x += Math.cos(angle) * r;
            z += Math.sin(angle) * r;
        }
        return new Vec3(x, groundBelow(level, x, z, beacon.y), z);
    }

    /**
     * 竖直往下找第一个有碰撞面高度。找不到就退回参考高度。
     * <p>
     * 用逐格 {@code getCollisionShape} 而不是 {@code level.clip} —— 后者要一个
     * {@code ClipContext}，而那个要 {@code Entity} 来构造碰撞上下文，这里没有合适的
     * 实体可传。
     * <p>
     * 从参考高度**上方** {@value #GROUND_PROBE_UP} 格开始往下扫：信标自己是落在
     * 某个方块顶面上的，从它自己的高度往下扫就能先撞到那块支撑方块，取 {@code y + 1}
     * 正好回到信标所在的高度 —— 所以这个函数对"信标就在地面"的情形是幂等的。
     */
    private static double groundBelow(ServerLevel level, double x, double z, double referenceY) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int top = Mth.floor(referenceY) + GROUND_PROBE_UP;
        int bottom = Mth.floor(referenceY) - GROUND_PROBE_DOWN;
        for (int y = top; y >= bottom; y--) {
            cursor.set(bx, y, bz);
            if (!level.getBlockState(cursor).getCollisionShape(level, cursor).isEmpty()) {
                return y + 1.0D;
            }
        }
        return referenceY;
    }

    /** Owner and dimension are authoritative for both ballistic timing and each fired wave. */
    static Vec3 launchOrigin(ServerLevel level, StratagemCall call, Vec3 target) {
        if (MissionDestroyerPresence.isMissionWorld(level)) {
            SuperDestroyerEntity ship = MissionDestroyerPresence.residentShip(level, call.ownerId());
            // Time the shot from its reserved cannon. The queue waits until that ship is live.
            return ship != null ? ship.cannonPosition()
                    : MissionDestroyerPresence.plannedOrigin(level, call.ownerId());
        }
        SuperDestroyerEntity ship = StratagemDestroyers.shipOf(level, call.ownerId());
        if (ship != null) return ship.cannonPosition();
        HD2Weapons.logger().info(
                "[HD2Weapons] no super destroyer for call {} - firing from the fallback "
                        + "altitude {} (use /hd2stratagem destroyer to place one)",
                call.callInstanceId(), String.format("%.0f", FALLBACK_ALTITUDE));
        return target.add(0.0D, FALLBACK_ALTITUDE, 0.0D);
    }

    /**
     * Resolves a thrown UTILITY call once its server clock deadline is due.
     *
     * <p>Package-visible for {@link StratagemRuntime#tick}. The call itself supplies the caller,
     * definition snapshot, level key and authoritative landing point; no client-selected business
     * target crosses this boundary.
     */
    static void resolveUtilityCall(StratagemCall call, ServerLevel level, long now) {
        if (call == null || level == null
                || call.payload().kind() != StratagemPayloadDefinition.Kind.UTILITY
                || !call.due(now) || !call.claimExecution()) {
            return;
        }
        Vec3 delivery = StratagemBeaconEntity.deliveryPoint(level, call);
        var resolution = new StratagemUtilityResolveEvent(
                call.callInstanceId(), call.ownerId(), call.definition().id(),
                call.levelKey().location().toString(),
                delivery.x, delivery.y, delivery.z, now);
        try {
            NeoForge.EVENT_BUS.post(resolution);
        } catch (RuntimeException e) {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] a StratagemUtilityResolveEvent listener threw for {}: {}",
                    call.definition().id(), e.toString());
        }
        finishCall(call, resolution.rejection());
    }

    /**
     * 炮弹命中。**这是载荷真正的触发点**（后续扩展：炮弹必须是真实体）。
     *
     * @param at 命中点 —— 由服务端弹道算出，不是信标坐标
     */
    public static void onShellImpact(OrbitalShellEntity shell, ServerLevel level, Vec3 at) {
        StratagemCall call = StratagemRuntime.call(shell.callInstanceId());
        if (call == null) {
            // 已经被取消（玩家死了 / 换维度 / 世界卸载）。炮弹已经自毁，什么都不用做。
            return;
        }
        if (!call.playerOwned() && call.executed()) return;
        // **每一发都引爆自己的那一下。** 弹幕的发数就是这么来的 ——
        // 这里不是「一次呼叫只炸一次」。
        armPayload(call, level, at);

        // 只有**最后一发**落地，这次呼叫才算结束。
        // 早先的实现是第一发就 finishCall，那样弹幕剩下 14 发会全部变成
        // 「查不到呼叫」的孤儿（伤害照常，但冷却提前开始、面板提前归零）。
        int left = call.countDownShell();
        if (left > 0) {
            // 还有炮弹在天上 —— 推一次状态，让 HUD 从"呼叫中"切到"打击进行中"，
            // 并且把倒计时续到最后一发落地。
            StratagemPlayerState state = StratagemRuntime.peek(call.ownerId());
            if (state != null && state.hasActiveCall(call.callInstanceId())) {
                // 同 finishCall：玩家可能正在输入下一个战备，别把他的阶段顶掉。
                state.setCallPhase(StratagemPhase.EXECUTING);
                ServerPlayer owner = onlineOwner(call);
                if (owner != null) {
                    int remaining = (int) Math.max(0L,
                            call.barrageEndTick() - StratagemRuntime.now());
                    send(owner, state, StratagemRuntime.now(), StratagemRejectReason.NONE,
                            remaining);
                }
            }
            return;
        }
        // 单次执行守卫之一。
        if (!call.claimExecution()) {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] duplicate shell impact for stratagem call {} - ignored",
                    call.callInstanceId());
            return;
        }
        if (call.playerOwned()) finishCall(call);
    }

    /** 信标在落地前消失（超时 / 被移除）。 */
    public static void onBeaconLost(StratagemBeaconEntity beacon) {
        StratagemCall call = StratagemRuntime.call(beacon.callInstanceId());
        if (call == null || call.landed()) {
            return;
        }
        HD2Weapons.logger().info("[HD2Weapons] stratagem beacon for call {} was lost in flight",
                call.callInstanceId());
        StratagemRuntime.cancelCall(call.callInstanceId(), "beacon lost");
        // ⚠️ 旧版这里是「cancelCall 之后才判 hasActiveCall」—— 那个判断**依赖
        // "cancelCall 不摘 id"这个 bug**。现在摘了，它会永远为假、什么都不做。
        // 用 resetSessionIfIdle：没有在飞呼叫了就复位（顺带把因此作废的球收回来）。
        StratagemRuntime.resetSessionIfIdle(StratagemRuntime.peek(call.ownerId()));
    }

    // ------------------------------------------------------------------ 载荷执行

    /**
     * 结算载荷。
     * <p>
     * <b>两段伤害，一条管线。</b> 直接命中段（静默）与爆炸段（带视觉）都是
     * {@link BlastEntity}，因此：
     * <ul>
     *   <li>穿甲走 HD2 十级体系，内外圈分界由 {@code BlastEntity.innerRadius()} 决定；</li>
     *   <li>Terminid 侧由 {@code AreaDamageHandler} 逐部位结算，应用部位护甲与爆炸抗性；</li>
     *   <li>击杀归因走 {@code KillCreditSource} → {@code KillFeed}，归给呼叫玩家。</li>
     * </ul>
     * 这里没有任何一处自己算伤害 —— 明令禁止。
     */
    static void executeCall(StratagemCall call, ServerLevel level, Vec3 impact) {
        armPayload(call, level, impact);
        if (!call.claimExecution()) {
            return;
        }
        finishCall(call);
    }

    /**
     * 在落点引爆一次载荷。
     * <p>
     * <b>和 {@link #finishCall} 拆开，是弹幕的前提。</b>
     * 单发时两者永远成对出现；弹幕时这个会被调 N 次，而 finishCall 只调一次。
     * <p>
     * 这里**没有任何一处自己算伤害**（明令禁止）—— 全部交给 BlastEntity。
     */
    private static void armPayload(StratagemCall call, ServerLevel level, Vec3 impact) {
        StratagemPlayerState state = StratagemRuntime.peek(call.ownerId());
        if (state != null && state.hasActiveCall(call.callInstanceId())) {
            // ⚠️ **这里原来是 `setPhase`，是实测反馈那个 bug 的真因。**
            //
            // armPayload 是**每一发炮弹落地都会跑**的（380 一场跑 15 次）。无条件写
            // EXECUTING 会把玩家"已经凑好码、球在手上"的 READY_TO_THROW 顶掉 ——
            // 客户端 holdingBall() 于是判 false，左键不再被拦，球就丢不出去了。
            // 实测反馈：「放出 380 后又输入了一个轨道精准拿在手里，等 380 炮弹落地
            // 再想丢就丢不了了」。
            state.setCallPhase(StratagemPhase.EXECUTING);
        }

        ServerPlayer owner = onlineOwner(call);
        StratagemPayloadDefinition payload = call.payload();

        // 归因 id：合成 id，不是真实 GunPack 武器。KillCredit 的 javadoc 明确支持这种用法 ——
        // 击杀计数只拿它和手持物比对，音效查找是 ifPresent，所以不会播放任何武器音效。
        KillCredit credit = !call.playerOwned() || payload.creditGunId() == null
                ? KillCredit.NONE
                : KillCredit.of(payload.creditGunId(), payload.creditGunId());

        // 震屏先发：它只是一条表现，和伤害结算没有先后依赖，
        // 但它决定了玩家"听到/感觉到"这次打击的时刻。
        float shakePower = com.myhd2.hd2weapons.combat.BlastPreset.shakePowerForStratagem(call.definition().id());
        StratagemNetworking.sendImpactNear(level, impact, SHAKE_RADIUS, shakePower);
        com.myhd2.hd2weapons.registry.HD2WeaponSounds.shell(level,impact,true);
        // 落点闪光照明。粒子不照亮任何东西，要真的亮就得放光源方块 ——
        // 见 StratagemFlash 的类注释（含为什么用自己的 temporary_light 而不是
        // 原版 Blocks.LIGHT：原版只能把"什么时候撤"记在内存里，崩溃会残留）。
        int lamps = StratagemFlash.flash(level, impact);
        HD2Weapons.logger().debug("[HD2Weapons] {} flash light(s) placed at impact", lamps);

        int directEntityId = -1;
        int blastEntityId = -1;
        if (payload.hasDirect()) {
            directEntityId = BlastEntity.armCreditedSilent(level, impact,
                    payload.directDamage(), payload.effectiveDirectRadius(),
                    payload.effectiveDirectRadius(), payload.directPenetration(),
                    payload.demolitionForce(), owner, credit)
                    .withFullRadiusDemolition(payload.fullRadiusDemolition()).getId();
        }
        if (payload.hasExplosion()) {
            blastEntityId = BlastEntity.armCredited(level, impact,
                    payload.explosionDamage(), payload.explosionRadius(),
                    payload.effectiveInnerRadius(), payload.explosionPenetration(),
                    payload.demolitionForce(), owner, credit)
                    .withFullRadiusDemolition(payload.fullRadiusDemolition()).getId();
        }
        if (!call.playerOwned()) call.setImpactEntityIds(directEntityId, blastEntityId);
        // 落点附加效果。**都在 BlastEntity 之外** —— 见 carveCrater 的注释。
        if (payload.breaksTerrain()) {
            int removed = carveCrater(level, impact, payload.terrainRadius());
            HD2Weapons.logger().debug(
                    "[HD2Weapons] stratagem {} carved {} block(s) (r={}) at impact",
                    call.definition().id(), removed, payload.terrainRadius());
        }
        if (payload.isIncendiary()) {
            igniteArea(level, impact, payload.explosionRadius(), payload.igniteSeconds(), call);
        }
    }

    /**
     * 在落点炸掉一个小球里的方块。
     * <p>
     * <b>为什么放在战备层，而不是 {@code BlastEntity}。</b>
     * {@code BlastEntity} 的既有不变式是"**从不碰方块**"，**所有武器爆炸都依赖它**
     * （明令"不用 vanilla {@code level.explode()} 代替 HD2 gameplay explosion"）。
     * 为了战备去动那条不变式，会把"枪的爆炸会不会拆家"变成一个新的待验证问题。
     * 地形破坏是**战备特有的表现**，放在这里影响面只有战备。
     * <p>
     * 跳过：空气、流体、以及挖不动的方块（{@code getDestroySpeed < 0}，例如基岩 / 屏障）。
     * 半径在**解析期**已经被 {@link StratagemPayloadDefinition#MAX_TERRAIN_RADIUS} 夹住，
     * 校验期再拦一次，这里不再夹。
     *
     * @return 实际挖掉多少方块
     */
    private static int carveCrater(ServerLevel level, Vec3 at, float radius) {
        int r = Mth.ceil(radius);
        double r2 = (double) radius * radius;
        int cx = Mth.floor(at.x);
        int cy = Mth.floor(at.y);
        int cz = Mth.floor(at.z);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int removed = 0;
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if ((double) dx * dx + (double) dy * dy + (double) dz * dz > r2) {
                        continue;
                    }
                    cursor.set(cx + dx, cy + dy, cz + dz);
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir() || !state.getFluidState().isEmpty()) {
                        continue;
                    }
                    if (state.getDestroySpeed(level, cursor) < 0.0F) {
                        // 挖不动（基岩 / 屏障 / 传送门框…）。
                        continue;
                    }
                    level.removeBlock(cursor, false);
                    removed++;
                }
            }
        }
        return removed;
    }

    /**
     * 把落点周围一个球内的活物点燃，并喷一圈火焰粒子。
     * <p>
     * <b>为什么用 {@code igniteForSeconds} 而不是"放火方块"。</b>
     * 放 {@code Blocks.FIRE} 会真的把森林点着、而且不可逆 —— 那是"地形破坏"的另一件事
     * （见 {@code terrainRadius}）。这里要的是 HD2 那种"弹幕覆盖期间整片地都在烧"的
     * 持续伤害感：点燃活物 + 粒子就够，而且**不会把玩家的建筑烧掉**。
     * <p>
     * 弹幕 25 发连着落，每发喷一轮 → 视觉上就是整片区域在持续燃烧。
     */
    private static void igniteArea(ServerLevel level, Vec3 at, float radius, float seconds,
                                   StratagemCall call) {
        StratagemPayloadDefinition payload = call.payload();
        KillCredit credit = payload.creditGunId() == null
                ? KillCredit.NONE
                : KillCredit.of(payload.creditGunId(), payload.creditGunId());
        double r = Math.max(1.0D, radius);
        AABB box = new AABB(at.x - r, at.y - r, at.z - r, at.x + r, at.y + r, at.z + r);
        int ignited = 0;
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (!target.isAlive()) {
                continue;
            }
            target.igniteForSeconds(seconds);
            ignited++;
        }
        // **在地上点起一片火场**（实测反馈：「轨道火应该在地上留下火焰的」）。
        //
        // ⚠️ 这不是"放火方块" —— 见 StratagemGroundFire 的类注释：
        // 它只喷粒子 + 反复点燃范围内的活物，**一个方块都不改**，
        // 所以不会把森林点着、也不会需要清理的东西。
        //
        // 火伤害 / 火穿甲来自 payload（HD2：Fire 100 + BurningHeavy 200 = 300，AP4），
        // 归因用与炮弹同一个合成 id。
        // **地火在地面烧多久** —— 与"活物被点着多久"分开：
        // HD2 里弹幕结束后地面还会继续烧一段时间（实测反馈也指出了这一点）。
        float groundSeconds = payload.effectiveGroundFireSeconds();
        int groundTicks = (int) (groundSeconds * 20.0F);
        StratagemGroundFire.light(level, at, radius, groundTicks,
                payload.fireDamage(), payload.firePenetration(), call.ownerId(), credit);
        // **火烧的地方也要亮**（实测反馈）。
        // 用与落点闪光同一套光源方块，但亮**地火的时长**。
        // ⚠️ 落地那一刻 armPayload 已经放过一次 1 秒的爆炸闪光 —— 同一个位置。
        // StratagemFlash.place() 遇到已有光源会**延长寿命**（不是跳过），
        // 所以这里能把那 1 秒续成地火的时长。旧版是"跳过"，于是地上烧着却是黑的。
        int fireLamps = StratagemFlash.flash(level, at, groundTicks);
        HD2Weapons.logger().debug(
                "[HD2Weapons] {} fire light(s) placed for {}s (ground fire)",
                fireLamps, groundSeconds);
        // 落地那一下额外喷一圈：火场是每 4 tick 一层，落地本身要有"炸开"的爆发感。
        // 同样用**自发光**粒子 —— 否则这一圈在夜里也是暗的。
        level.sendParticles(
                com.myhd2.hd2weapons.registry.HD2WeaponParticles.HD2_FIRE_GLOW.get(),
                at.x, at.y + 0.4D, at.z, 24, r * 0.5D, 0.4D, r * 0.5D, 0.02D);
        level.sendParticles(ParticleTypes.LARGE_SMOKE, at.x, at.y + 0.8D, at.z,
                10, r * 0.4D, 0.5D, r * 0.4D, 0.01D);
        HD2Weapons.logger().debug(
                "[HD2Weapons] napalm ignited {} entity(ies) for {}s, fire patch r={}",
                ignited, seconds, radius);
    }

    /**
     * 这次呼叫收尾：从活动表摘掉、进冷却、通知客户端。
     * <p>
     * 单发在唯一那一发落地时调；弹幕在**最后一发**落地时调。
     */
    private static void finishCall(StratagemCall call) {
        finishCall(call, StratagemRejectReason.NONE);
    }

    private static void finishCall(StratagemCall call, StratagemRejectReason reason) {
        // ⚠️ ONE CLOCK. See the header note on StratagemRuntime.now().
        long now = StratagemRuntime.now();
        StratagemPlayerState state = StratagemRuntime.peek(call.ownerId());
        ServerPlayer owner = onlineOwner(call);

        // 从活动表里摘掉 —— 这一刻起这次 call 就算完成了，重复执行请求查不到它。
        StratagemRuntime.finishCall(call.callInstanceId(), reason == StratagemRejectReason.NONE);

        if (state != null) {
            // ⚠️ 这里**不再** `removeActiveCall` —— 已经挪进 `StratagemRuntime.finishCall`，
            // 那是唯一的活动表移除点（见那里的长注释：靠每个调用点记得补已经漏过两次）。
            // ⚠️ **这里不再记代价** —— 已经挪到 spawnBeacon（投出那一刻）。
            // 两处都记会扣两次冷却 / 扣两次次数。
            //
            // ⚠️ **阶段变更不能覆盖玩家自己正在进行的输入。**
            // 他完全可能一边等这次弹幕打完、一边已经凑好了下一个战备的码（球在手上）；
            // 无条件写会把 READY_TO_THROW 覆盖成 COOLDOWN，那颗球就投不出去了。
            if (!state.isPlayerSession()) {
                state.setDisplayId(call.definition().id());
            }
            // 还有别的呼叫在天上（380 + 轨道精准并存）就停在 CALLING_IN ——
            // 面板上显示"还在打"，而不是"在冷却"。
            // setCallPhase 自己会拒绝覆盖玩家的会话，再包一层 if。
            state.setCallPhase(state.activeCallCount() > 0
                    ? StratagemPhase.CALLING_IN : StratagemPhase.COOLDOWN);
            if (owner != null) {
                send(owner, state, now, reason);
                // 冷却刚刚开始 —— 面板上的倒计时要从这一刻起算，所以这里补一次清单。
                sendLoadout(owner, state, now);
            }
        }

        if (reason != StratagemRejectReason.NONE) {
            HD2Weapons.logger().info("[HD2Weapons] stratagem {} rejected: call={} reason={}",
                    call.definition().id(), call.callInstanceId(), reason);
            return;
        }

        // 载荷参数这里还能从 call 拿到，落点拿不到了 —— 落点属于 armPayload 那次调用，
        // 弹幕里每发都不一样，收尾日志里写一个反而会误导。
        StratagemPayloadDefinition payload = call.payload();
        HD2Weapons.logger().info(
                "[HD2Weapons] stratagem {} finished: call={} owner={} shells={} "
                        + "direct={} blast={}@{} AP{} inner={}",
                call.definition().id(), call.callInstanceId(),
                owner == null ? call.ownerId().toString() : owner.getName().getString(),
                call.playerOwned() ? payload.shellCount() : 1,
                payload.hasDirect() ? String.format("%.0f", payload.directDamage()) : "off",
                String.format("%.0f", payload.explosionDamage()),
                String.format("%.1f", payload.explosionRadius()),
                payload.explosionPenetration(),
                String.format("%.2f", payload.effectiveInnerRadius()));
    }

    // ------------------------------------------------------------------ 内部

    private static void spawnBeacon(ServerPlayer player, StratagemPlayerState state,
                                    StratagemDefinition def, StratagemPayloadDefinition payload,
                                    long now) {
        spawnBeacon(player, state, def, payload, now, false);
    }

    private static void spawnBeacon(ServerPlayer player, StratagemPlayerState state,
                                    StratagemDefinition def, StratagemPayloadDefinition payload,
                                    long now, boolean dropInPlace) {
        if(def.category()==StratagemDefinition.Category.OBJECTIVE && (dropInPlace || state.inputTarget()==null
                || !state.targetMatches() || !StratagemAvailability.isListed(player.getUUID(),def))) {
            abortThrow(player,state,now,StratagemRejectReason.NOT_AT_OBJECTIVE);
            return;
        }
        // 球已经用掉了 —— 收回来并把主手还原。这里是**唯一**的收球点：
        // 正常投掷、脱手触发与 /hd2stratagem call 都从这里出去，不会漏。
        StratagemRuntime.reclaimBall(player);
        UUID callInstanceId = UUID.randomUUID();
        StratagemCall call = new StratagemCall(callInstanceId, player.getUUID(), def, payload,
                player.serverLevel().dimension(), now);
        if(def.category()==StratagemDefinition.Category.OBJECTIVE)call.bindObjective(state.inputTarget());
        StratagemBeaconEntity beacon = dropInPlace
                ? StratagemBeaconEntity.dropFrom(player.serverLevel(), player, callInstanceId, def.id().toString())
                : StratagemBeaconEntity.throwFrom(player.serverLevel(), player, callInstanceId, def.id().toString());
        call.setBeaconEntityId(beacon.getId());
        StratagemRuntime.registerCall(call);

        if (!state.addActiveCall(callInstanceId)) {
            // 并发上限。理论上 begin() 已经挡过，这里是第二道。
            send(player, state, now, StratagemRejectReason.ALREADY_ACTIVE);
            beacon.discard();
            StratagemRuntime.finishCall(callInstanceId, false);
            return;
        }
        // 球已经投出去了 —— **会话到此结束**（pendingId / 已输入的格子都不再有意义）。
        // 必须先结束会话：下面的 setCallPhase 会拒绝覆盖"玩家还在会话里"的状态。
        state.clearTransient();
        state.setDisplayId(def.id());
        state.setCallPhase(StratagemPhase.BEACON_ACTIVE);
        // ⚠️ **代价记在投出这一刻，不是打完那一刻。**
        //
        // HD2 的冷却就是从"扔出球"开始走的。旧版记在 `finishCall`（弹幕打完）里，
        // 于是 380 在飞的那 26.5 秒里它**根本不在冷却中** —— `freshCandidates` 自然放行，
        // 玩家可以再输一次同一个码。实测反馈「丢完战备球后…你能无视冷却再输入一个战备」。
        //
        // 放在 `addActiveCall` 成功之后：否则并发上限被拒时已经扣了代价却没登记呼叫。
        state.applyCallCost(def, now);
        // ⚠️ 2026-12-18：投出后不再立刻重开输入会话（旧版调 restartInputAfterThrow 把
        // phase 设成 INPUTTING）。cd=0 的 resupply 投出后永远能重开，于是 phase 一直停在
        // INPUTTING —— HD2Mission 的 V/G/Tab 都读这个阶段，投完补给按键全被拦，
        // 按 V 一直提示"请先结束当前动作"。
        // 连续输入不需要它：附录 AB 之后闸门已放宽到"面板开着"
        // （StratagemReadiness.inputAction 在非 INPUTTING 阶段返回 BEGIN_AND_DIRECTION）。
        send(player, state, now, StratagemRejectReason.NONE);
        // 冷却刚刚开始 —— 左侧面板上的倒计时要从这一刻起算，所以这里补一次清单。
        // （旧版只在 `finishCall` 里发，那已经是 26 秒之后了。）
        sendLoadout(player, state, now);

        HD2Weapons.logger().info(
                "[HD2Weapons] {} {} stratagem beacon: {} call={} beaconId={}",
                player.getName().getString(), dropInPlace ? "dropped live" : "threw",
                def.id(), callInstanceId, beacon.getId());
    }

    /** 现查者。查不到（已登出 / 已换维度）就返回 null，伤害照常结算但不归因。 */
    private static ServerPlayer onlineOwner(StratagemCall call) {
        if (!call.playerOwned()) {
            return null;
        }
        ServerLevel level = StratagemRuntime.levelOf(call);
        if (level == null) {
            return null;
        }
        return level.getServer().getPlayerList().getPlayer(call.ownerId());
    }

    /** 当前装备里"现在就能用"的战备。 */
    private static List<StratagemDefinition> freshCandidates(StratagemPlayerState state, long now) {
        List<StratagemDefinition> out = new ArrayList<>();
        for (ResourceLocation id : state.equipped()) {
            StratagemDefinition def = StratagemRegistry.get(id);
            if (def != null && state.usability(def, now) == StratagemRejectReason.NONE
                    && (def.category()!=StratagemDefinition.Category.OBJECTIVE
                        || StratagemAvailability.isListed(state.playerId(),def))) {
                out.add(def);
            }
        }
        return out;
    }

    /** 一个都用不了时的原因：优先报冷却，其次报没次数。 */
    private static StratagemRejectReason whyNothingUsable(StratagemPlayerState state, long now) {
        boolean sawCooldown = false;
        boolean sawCharges = false;
        for (ResourceLocation id : state.equipped()) {
            StratagemDefinition def = StratagemRegistry.get(id);
            if (def == null || !def.enabled()) {
                continue;
            }
            StratagemRejectReason why = state.usability(def, now);
            if (why == StratagemRejectReason.ON_COOLDOWN) {
                sawCooldown = true;
            } else if (why == StratagemRejectReason.NO_CHARGES) {
                sawCharges = true;
            }
        }
        if (sawCooldown) {
            return StratagemRejectReason.ON_COOLDOWN;
        }
        return sawCharges ? StratagemRejectReason.NO_CHARGES : StratagemRejectReason.DISABLED;
    }

    private static void send(ServerPlayer player, StratagemPlayerState state, long now,
                             StratagemRejectReason reason) {
        send(player, state, now, reason, 0);
    }

    /**
     * 下发装备清单（左侧战备面板要显示的那张表）。
     * <p>
     * <b>只在变化时调用</b>：登录 / {@code give} / {@code take} / 一次呼叫结束。
     * 冷却剩余时间是客户端本地倒计时的，所以"数字变了"不构成一次下发理由 ——
     * 否则就又变成每 tick 同步了（禁止）。
     * <p>
     * 条目数上限 {@link StratagemLoadoutPayload#MAX_ENTRIES}：超过就截断并记一条警告。
     * 一个玩家带 17 件战备不是玩法需求，是数据出了问题。
     */
    public static void sendLoadout(ServerPlayer player, StratagemPlayerState state, long now) {
        if (player == null || state == null) {
            return;
        }
        List<StratagemLoadoutPayload.Entry> entries = new ArrayList<>();
        List<ResourceLocation> equipped = new ArrayList<>(state.equipped());
        // Stable order inside each group. Reinforcement must stay in the first row.
        equipped.sort(java.util.Comparator.comparingInt(id -> {
            var def = StratagemRegistry.get(id);
            return def != null && def.category() == StratagemDefinition.Category.SQUAD ? 0 : 1;
        }));
        if (equipped.remove(REINFORCE_ID)) {
            equipped.addFirst(REINFORCE_ID);
        }
        for (ResourceLocation id : equipped) {
            StratagemDefinition def = StratagemRegistry.get(id);
            if (def == null) {
                continue;
            }
            // A mission stratagem is listed only where it applies (`Category.OBJECTIVE`): HD2 offers
            // "上传数据" at the terminal and nowhere else. The same predicate gates the input in
            // `direction()`, so the menu and the rule cannot disagree - a menu that lists something
            // the server will refuse is worse than no menu entry at all, and a menu that hides
            // something the server accepts teaches the player that the feature is broken.
            if (!StratagemAvailability.isListed(player.getUUID(), def)) {
                continue;
            }
            if (entries.size() >= StratagemLoadoutPayload.MAX_ENTRIES) {
                HD2Weapons.logger().warn(
                        "[HD2Weapons] {} has more than {} equipped stratagems - the loadout "
                                + "panel only shows the first {}",
                        player.getName().getString(), StratagemLoadoutPayload.MAX_ENTRIES,
                        StratagemLoadoutPayload.MAX_ENTRIES);
                break;
            }
            //  #2: reinforce's authoritative count is HD2Mission's pool, delivered
            // via ReinforcementPoolEvent — ride the charges display channel (x/y by the icon).
            int charges = state.chargesOf(def, now);
            int maxCharges = def.unlimitedCharges() ? -1 : def.maxCharges();
            int cooldownTicks = state.remainingGateTicks(def, now);
            if (REINFORCE_ID.equals(id)) {
                int remaining = StratagemReinforcementPool.remaining(player.getUUID());
                int initial = StratagemReinforcementPool.initial(player.getUUID());
                if (remaining >= 0 && initial >= 0) {
                    charges = remaining;
                    maxCharges = initial;
                    cooldownTicks = Math.max(cooldownTicks,
                            StratagemReinforcementPool.supplyRemainingTicks(player.getUUID(), now));
                }
            }
            entries.add(new StratagemLoadoutPayload.Entry(
                    id.toString(),
                    def.category()==StratagemDefinition.Category.OBJECTIVE && !state.objectiveCaption().isEmpty()
                            ? state.objectiveCaption() : def.display(),
                    def.sequenceString(),
                    cooldownTicks,
                    charges,
                    maxCharges));
        }
        StratagemNetworking.sendLoadout(player,
                new StratagemLoadoutPayload(List.copyOf(entries)));
    }

    private static void send(ServerPlayer player, StratagemPlayerState state, long now,
                             StratagemRejectReason reason, int durationOverride) {
        if (player == null || state == null) {
            return;
        }
        StratagemNetworking.sendState(player, statePayload(state, now, reason, durationOverride));
    }

    /**
     * 组装下发给客户端的权威状态。
     * <p>
     * 这是"客户端只负责画"的那一半：序列、进度、阶段、剩余时长全部由这里给出。
     * 客户端不加载任何战备 JSON，因此不存在"客户端与服务端定义不一致"这条故障线。
     *
     * @param durationOverride 非 0 时用它当当前阶段的剩余时长（call-in 倒计时用），
     *                         否则按冷却剩余算
     */
    public static StratagemStatePayload statePayload(StratagemPlayerState state, long now,
                                                     StratagemRejectReason reason,
                                                     int durationOverride) {
        StratagemPhase phase = state.phase();
        ResourceLocation displayId = state.displayId();
        StratagemDefinition def = displayId == null ? null : StratagemRegistry.get(displayId);

        String sequence = "";
        if (phase == StratagemPhase.INPUTTING) {
            List<StratagemDefinition> candidates = state.candidates();
            if (!candidates.isEmpty()) {
                sequence = candidates.get(0).sequenceString();
            }
        } else if (def != null) {
            sequence = def.sequenceString();
        }

        int duration = durationOverride;
        int charges = -1;
        if (def != null) {
            charges = state.chargesOf(def, now);
            if (duration == 0 && phase == StratagemPhase.COOLDOWN) {
                // 两种模式都走这里：COOLDOWN 给剩余冷却，CHARGES 给"下一格回充还要多久"。
                duration = state.remainingGateTicks(def, now);
            }
        }

        return new StratagemStatePayload(
                phase.ordinal(),
                displayId == null ? "" : displayId.toString(),
                sequence,
                state.entered().size(),
                Math.max(0, duration),
                charges,
                reason.index());
    }
}
