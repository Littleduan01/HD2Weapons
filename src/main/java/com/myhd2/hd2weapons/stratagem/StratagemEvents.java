package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.UUID;

/**
 * 战备的生命周期清理与每 tick 兜底。
 * <p>
 * 照抄项目既有惯例（{@code HD2Enemies/surface/RideCleanupEvents}）：<b>每一条"玩家可能带着
 * 残留状态离开"的路径都单独挂一个监听器</b>，而不是指望某一个事件能覆盖全部。
 * 这些监听器里大多数在正常情况下什么都不会做 —— 它们存在的意义是当某一个路径被漏掉时，
 * 故障是"没清理"而不是"玩家永远叫不出战备了"。
 * <p>
 * 覆盖的全部条目：
 * <pre>
 *   player logout        → forgetPlayer（取消 call + 删掉整条玩家记录）
 *   player death         → 取消 call + 清临时状态（保留冷却）
 *   player respawn       → 再清一次（重生是新实体，覆盖 id 复用）
 *   dimension change     → 取消 call + 清临时状态（信标留在旧维度）
 *   server/world unload  → clearAll / 按维度取消
 *   beacon removed       → StratagemRuntime.tick 里的检测
 *   call cancelled       → StratagemRuntime.cancelCall
 *   payload completed    → StratagemRuntime.finishCall
 * </pre>
 * <p>
 * Also maintains the per-owner mission fleet and the index used for orbital launches.
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class StratagemEvents {

    private StratagemEvents() {
    }

    /**
     * 登录：补上默认 loadout。
     * <p>
     * <b>只在"这个玩家还没有任何装备"时补。</b>
     * <p>
     * ⚠️ <b>2026-09-27 更正（附录 R.4）：</b>旧版这里写的是"只在这次会话还没有状态时补
     * —— 所以 {@code /hd2stratagem take} 的效果活不过一次重连"。那句话现在**不成立**了：
     * {@code StratagemRuntime.forgetPlayer} 不再无脑删记录，登出后带冷却的记录会保留，
     * 于是**同一个服务器进程内的重连，装备是留着的**（§2 的"不做永久解锁"管的是
     * 跨会话的账号级持久化，不是同一次会话内的连续性）。
     * 服务端重启后依然会回到默认那一套 —— 那才是 §9 要求的那条线。
     * <p>
     * 顺带把 {@code equip()} 的次数初始化跑一遍 —— CHARGES 模式的战备是在装备那一刻
     * 拿到满次数的，不在登录时装备就会永远显示 0 次。
     */
    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        StratagemPlayerState state = StratagemRuntime.state(event.getEntity().getUUID());
        // 只在**还没有装备**时补默认 loadout。重连时装备是留着的，不能覆盖。
        if (state.equipped().isEmpty()) {
            int added = 0;
            for (StratagemDefinition def : StratagemRegistry.snapshot().defaultLoadout()) {
                if (state.equip(def)) {
                    added++;
                }
            }
            if (added > 0) {
                HD2Weapons.logger().info("[HD2Weapons] default stratagem loadout for {}: {}",
                        event.getEntity().getName().getString(), state.equipped());
            }
        }
        // ⚠️ **无论是不是重连都要推清单。**
        // 旧"本次会话已经有状态"时直接 return —— 那时是对的，因为登出会删掉
        // 整条记录，重连必然走到补默认那一支。现在登出会**保留**带冷却的记录
        // （见 StratagemRuntime.forgetPlayer），重连就会走进那条早退分支，
        // 左侧面板会空着直到玩家自己按一次键。
        if (event.getEntity() instanceof ServerPlayer player) {
            // ⚠️ ONE CLOCK - see StratagemRuntime.now().
            StratagemService.sendLoadout(player, state, StratagemRuntime.now());
            // 任务世界常驻超级驱逐舰：登录就直接落进 mission_* 的情形
            // （Velocity 把玩家送进 worker-01 的后端时就是这样，没有"换维度"这一步）。
            MissionDestroyerPresence.onPlayerEnteredWorld(player);
        }
    }

    /**
     * 登出。
     * <p>
     * 也是<b>跨服切换（backend switch）</b>的清理点：Velocity 多后端下，玩家从 A 服切到 B 服
     * 对后端而言就是"在 A 服登出"。mod 侧看不到 Velocity 的事件，登出是唯一可用的信号。
     * （这一点标 INFERENCE —— 未实机验证切服时的触发时序，见 FINAL REPORT 的 PENDING。）
     */
    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        // 先还球再忘掉 —— 忘了之后那张物品簿记就没了，主手那件就再也还不回去。
        if (event.getEntity() instanceof ServerPlayer player) {
            StratagemRuntime.reclaimBall(player);
        }
        StratagemRuntime.forgetPlayer(event.getEntity().getUUID());
        // Which objective stratagems this player could see. Same reasoning as the map above: a
        // per-player record whose owner is gone is growth with no reader.
        StratagemAvailability.forget(event.getEntity().getUUID());
        StratagemReinforcementPool.forget(event.getEntity().getUUID());
    }

    /**
     * The availability facts HD2Objectives publishes, and the loadout re-send they imply.
     *
     * <p>This is the receiving end of the one-way arrangement described in
     * {@link StratagemAvailabilityEvent}: HD2Objectives knows where the mission's objectives are and
     * who is near one, HD2Weapons cannot ask, so the fact arrives as an event.
     *
     * <p>The re-send is gated on {@code StratagemAvailability.onAvailability}'s return value rather
     * than fired unconditionally. A publisher that repeats itself — and HD2Objectives recomputes
     * proximity as the player walks — must not turn into a loadout broadcast per tick, which is the
     * per-tick sync the work order forbids. Only a real change costs a packet.
     */
    @SubscribeEvent
    public static void onStratagemAvailability(StratagemAvailabilityEvent event) {
        if (event == null || event.playerId() == null) {
            return;
        }
        if (!StratagemAvailability.onAvailability(event.playerId(), event.stratagemId(),
                event.available())) {
            return;
        }
        ServerPlayer player = StratagemRuntime.online(event.playerId());
        if (player == null) {
            // The fact was recorded and there is nobody to tell right now. The next loadout send —
            // login, respawn, dimension change — picks it up, so dropping the packet here loses
            // nothing.
            return;
        }
        StratagemPlayerState state = StratagemRuntime.state(event.playerId());
        if (state != null) {
            StratagemService.sendLoadout(player, state, StratagemRuntime.now());
        }
    }

    /**
     *  #2: the reinforcement pool snapshot from HD2Mission (the authoritative
     * counter lives there). The loadout's reinforce row shows pool size and any supply countdown.
     * The deadline stays fixed while the clock advances, so only changes trigger a re-send.
     */
    @SubscribeEvent
    public static void onReinforcementPool(ReinforcementPoolEvent event) {
        if (event == null || event.playerId() == null) {
            return;
        }
        if (!StratagemReinforcementPool.onPool(event.playerId(), event.remaining(),
                event.initial(), event.supplyDueTick())) {
            return;
        }
        ServerPlayer player = StratagemRuntime.online(event.playerId());
        if (player == null) {
            return;
        }
        StratagemPlayerState state = StratagemRuntime.state(event.playerId());
        if (state != null) {
            StratagemService.sendLoadout(player, state, StratagemRuntime.now());
        }
    }

    /**
     * "This objective's effect is running for this player" — the input half of the upload lock.
     *
     * <p>No loadout re-send here, unlike {@link #onStratagemAvailability}: the menu still lists the
     * option (the player is standing at the terminal, so it belongs there), it is the <i>input</i>
     * that is refused while the bar moves. Re-sending on every start and stop would be two extra
     * packets per upload for no visible change.
     */
    @SubscribeEvent
    public static void onStratagemInProgress(StratagemInProgressEvent event) {
        if (event == null) {
            return;
        }
        StratagemAvailability.onInProgress(event.playerId(), event.stratagemId(),
                event.inProgress(), event.progress());
        // …and straight out to the client that has to draw it.
        //
        // The event arrives already throttled by its publisher (every 10 ticks — see
        // TerminalComponent.publishUploadProgress), so this forwards rather than throttling again:
        // two throttles in series would make the bar stutter for no gain, and a second one here would
        // also be a second place to get the interval wrong.
        ServerPlayer player = StratagemRuntime.online(event.playerId());
        if (player != null) {
            com.myhd2.hd2weapons.stratagem.network.StratagemNetworking.sendProgress(player,
                    new com.myhd2.hd2weapons.stratagem.network.StratagemProgressPayload(
                            event.stratagemId(), event.progress(), event.inProgress()));
        }
    }

    /** 死亡：若手里正攥着已就绪的战备球则脱手掉落并立即触发，再清临时输入态并保留已投出的轨道战备。 */
    @SubscribeEvent
    public static void onPlayerDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            StratagemService.dropHeldBeacon(player);
            abandonActiveCall(player, "player died", false);
        }
    }

    /** 重生：重生是一个新实体（新 id），再清一次临时输入态并确保战舰在场，不取消已投出的轨道战备。 */
    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        abandonActiveCall(event.getEntity(), "player respawned", false);
        // 重生点可能就在任务世界里（被虫打死之后原地复活）—— 天上有船这条不变式要重新保证。
        if (event.getEntity() instanceof ServerPlayer player) {
            MissionDestroyerPresence.onPlayerEnteredWorld(player);
        }
    }

    /** 换维度：信标留在旧维度，必须取消。 */
    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        abandonActiveCall(event.getEntity(), "dimension change", true);
        // Leaving a world drops its objective stratagems: the terminal they belong to is not in the
        // world the player is now in, and the publisher for the old world will not speak again.
        // Without this the option would stay in the menu until something else happened to re-send.
        StratagemAvailability.forget(event.getEntity().getUUID());
        // Entering another mission reserves a new slot there. The former mission retains its ship.
        if (event.getEntity() instanceof ServerPlayer player) {
            MissionDestroyerPresence.onPlayerChangedDimension(player, event.getTo());
        }
    }

    @SubscribeEvent
    public static void onShipJoined(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level
                && event.getEntity() instanceof SuperDestroyerEntity ship) {
            StratagemDestroyers.onShipJoined(level, ship);
        }
    }

    @SubscribeEvent
    public static void onShipLeft(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level
                && event.getEntity() instanceof SuperDestroyerEntity ship) {
            StratagemDestroyers.onShipLeft(level, ship);
            MissionDestroyerPresence.onShipLeftWorld(level, ship);
        }
    }

    /**
     * 每 tick 的兜底。
     * <p>
     * 只在有进行中的呼叫时才会做任何事，而且<b>只遍历呼叫表，不遍历玩家</b>
     * 禁止每 tick 扫所有玩家）。见 {@link StratagemRuntime#tick}。
     */
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        StratagemRuntime.tick(event.getServer());
        // ⚠️ 这里**不再**有"撤掉到期的落点光源"这一步。
        // 光源方块现在自己带到期时间（存在方块实体的 NBT 里，跟区块存档走），
        // 由它自己的 ticker 到点自删 —— 所以既不需要这张每 tick 的清理，
        // 崩溃重启后也不会残留。见 TemporaryLightBlock。
        // 弹幕波次：到点的波在这里发射（见 StratagemBarrage）。
        StratagemBarrage.tick(event.getServer());
        // 地面火场：到点的熄灭，其余喷粒子 / 续火（见 StratagemGroundFire）。
        StratagemGroundFire.tick(event.getServer());
        // Ship reconciliation has its own low-frequency schedule.
        MissionDestroyerPresence.tick(event.getServer());
    }

    /** 世界卸载：把这个世界里的呼叫全部取消。 */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            // 客户端也会收到这个事件。客户端没有战备运行时状态，直接跳过。
            return;
        }
        // 任务世界的船随世界一起走：整条记录 + 这个世界的炮口登记一起撤掉，
        // 否则下一个任务世界（或大厅）会继承上一个世界的坐标。
        MissionDestroyerPresence.onLevelUnload(level);
        for (StratagemCall call : StratagemRuntime.activeCalls()) {
            if (level.dimension().equals(call.levelKey())) {
                StratagemPlayerState state = StratagemRuntime.peek(call.ownerId());
                StratagemRuntime.cancelCall(call.callInstanceId(), "level unloaded");
                // 同 onBeaconLost：旧版那个 `hasActiveCall` 判断依赖"cancelCall 不摘 id"，
                // 现在摘了就会永远为假。改用 resetSessionIfIdle。
                StratagemRuntime.resetSessionIfIdle(state);
            }
        }
    }

    /** 服务端停止：整表清空。 */
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        StratagemRuntime.clearAll("server stopping");
        MissionDestroyerPresence.clear(event.getServer());
        StratagemDestroyers.clear("server stopping");
        // ⚠️ 光源方块不需要在这里清 —— 它的到期 tick 存在区块存档里，
        // 重启后自己会删。见 TemporaryLightBlock。
        StratagemBarrage.clearAll("server stopping");
        StratagemGroundFire.clearAll(event.getServer(), "server stopping");
        // Per-player availability records. Same reason as the rest of this block: the map is keyed by
        // player id, and a server that outlives a player set must not carry them forward.
        StratagemAvailability.clear();
    }

    /** 取消该玩家进行中的呼叫并清掉临时状态。冷却与装备保留。 */
    private static void abandonActiveCall(net.minecraft.world.entity.player.Player player,
                                          String why, boolean cancelInFlight) {
        if (player == null) {
            return;
        }
        // 手上那颗球也要收回来，否则死亡/换维度之后它会一直留在手里。
        if (player instanceof ServerPlayer serverPlayer) {
            StratagemRuntime.reclaimBall(serverPlayer);
        }
        StratagemPlayerState state = StratagemRuntime.peek(player.getUUID());
        if (state == null) {
            return;
        }
        if (cancelInFlight) {
            // 换维度时信标留在旧维度，必须取消全部在飞呼叫。
            for (UUID callId : java.util.List.copyOf(state.activeCallIds())) {
                StratagemRuntime.cancelCall(callId, why);
            }
        }
        state.clearTransient();
        HD2Weapons.logger().debug("[HD2Weapons] stratagem state cleared for {} ({}, cancelInFlight={})",
                player.getName().getString(), why, cancelInFlight);
    }
}
