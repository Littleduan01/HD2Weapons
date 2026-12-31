package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.registry.HD2WeaponItems;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.world.item.ItemStack;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 战备运行时的全局状态表。
 * <p>
 * <b>两张表，都按 UUID 索引，都有明确的移除点。</b>
 * <ul>
 *   <li>{@code PLAYERS} —— 每个在线并用过战备的玩家一条；<b>登出即移除</b>。</li>
 *   <li>{@code ACTIVE_CALLS} —— 每个进行中的呼叫一条；<b>执行完 / 被取消即移除</b>。</li>
 * </ul>
 * 没有"历史列表"这种东西。计数走 {@code long} 累加器，不存对象 ——
 * 明确禁止"无界 call history"，而一个只会往上加的计数器不会增长内存。
 * <p>
 * <b>tick 只遍历 ACTIVE_CALLS。</b> 玩家的冷却与次数是惰性求值的（见
 * {@link StratagemPlayerState}），因此这里<b>没有任何针对玩家的每 tick 扫描</b>。
 * 遍历量 = 当前并发呼叫数，而不是在线人数。
 * <p>
 * tick 存在的唯一理由是"兜底"：信标可能因为区块卸载、{@code /kill}、
 * 或某个我们没预料到的路径消失，而一次 call 如果永远不结束，它的 map 条目就永远不会被删。
 * 所以这里做两件事：超时清理，以及"信标实体不在了"检测。
 */
public final class StratagemRuntime {

    /**
     * 一次 call 的最长寿命：2 分钟。
     * <p>
     * 正常路径远短于它（飞行几秒 + call-in 几秒）。这个值只是"绝不允许永久残留"的硬上界，
     * 不是玩法参数。
     */
    private static final long MAX_CALL_LIFETIME_TICKS = 20L * 120L;

    /**
     * 多久清一次"登出后保留的冷却记录"里已经过期的条目（tick）。1 分钟。
     * <p>
     * 它是"这张表不会随时间无限长大"的保证：任何一条保留记录最多
     * 活到它的冷却结束，所以表的大小被"最近一个冷却窗口内投过战备、且已经登出"
     * 的玩家数界住。**不是每 tick 扫玩家**（禁止）。
     */
    private static final long RETAIN_PRUNE_INTERVAL = 20L * 60L;

    private static final Map<UUID, StratagemPlayerState> PLAYERS = new HashMap<>();
    private static final Map<UUID, StratagemCall> ACTIVE_CALLS = new HashMap<>();

    private static long callsCreated;
    private static long callsCompleted;
    private static long callsCancelled;

    private StratagemRuntime() {
    }

    // ------------------------------------------------------------------ 玩家

    /** 取（必要时创建）玩家状态。 */
    public static StratagemPlayerState state(UUID playerId) {
        return PLAYERS.computeIfAbsent(playerId, StratagemPlayerState::new);
    }

    /** 只读，不创建。 */
    public static StratagemPlayerState peek(UUID playerId) {
        return playerId == null ? null : PLAYERS.get(playerId);
    }

    /**
     * 玩家离开：取消他的呼叫，并把整条记录删掉。
     * <p>
     * <b>连冷却一起删是刻意的。</b> 要求"不做跨服务器永久持久化、只做
     * session/mission-local"，§19 要求"不能出现永久增长的 map"。把冷却留在内存里等着
     * 一个可能永远不回来的 UUID，是两头都不占的做法。代价是重连会重置冷却，
     * 这一条明确记在 FINAL REPORT 的 Known GAP 里，不假装没有。
     */
    public static void forgetPlayer(UUID playerId) {
        reclaimBallOnLeave(playerId);
        StratagemPlayerState state = PLAYERS.get(playerId);
        if (state == null) {
            return;
        }
        // 登出：把这次玩家所有在飞的呼叫都收掉（炮弹与信标属于世界，不该跟着人走）。
        for (UUID callId : java.util.List.copyOf(state.activeCallIds())) {
            cancelCall(callId, "player left");
        }
        state.target(null);
        state.caption("");
        state.clearTransient();
        // ⚠️ **不再无脑删掉整条记录。**
        //
        // 要求"只做 session/mission-local、不做跨服务器永久持久化"，而
        // **同一个服务器进程内的重连属于同一个 session** —— 把冷却一起删掉，
        // 等于给了玩家一个"重连即刷新冷却"的漏洞
        // （实测反馈：「重进服务器冷却就会重置」）。
        //
        // 所以改成：**只在"这条记录已经没有任何值得记住的东西"时才删。**
        // 判据是"所有冷却都过期、次数也回满了"（见 hasAnythingToRemember）。
        // 于是表的大小被"最近一个冷却窗口内投过战备、且已经登出"的玩家数界住，
        // 不会无限增tick 里每分钟再清一次过期的。
        //
        // ⚠️ **依然不写盘。** 服务端重启后冷却归零 —— 这是 §9 的明确要求，不是遗漏。
        long now = now();
        state.markRetained(retainUntil(state, now));
        if (state.hasAnythingToRemember(now)) {
            HD2Weapons.logger().debug(
                    "[HD2Weapons] keeping stratagem state for {} across logout - "
                            + "cooldown / charges are still meaningful", playerId);
            return;
        }
        PLAYERS.remove(playerId);
    }

    // ------------------------------------------------------------------ 战备球

    /** Hotbar 1/2 guns, 3 support, 4 grenades, 5 stratagem. Never hide a real stack in RAM. */
    public static final int BALL_SLOT = 4;
    private static final Map<UUID, Integer> RETURN_SLOT = new HashMap<>();

    public static boolean hasIssuedBall(UUID playerId) {
        return RETURN_SLOT.containsKey(playerId);
    }

    public static boolean holdingIssuedBall(ServerPlayer player) {
        return player != null && hasIssuedBall(player.getUUID()) && player.getInventory().selected == BALL_SLOT
                && player.getMainHandItem().is(HD2WeaponItems.STRATAGEM_BALL.get());
    }

    /** A pre-existing fifth-slot item stays in the inventory, even across a disconnect. */
    public static boolean issueBall(ServerPlayer player) {
        if (player == null) return false;
        UUID id = player.getUUID();
        if (hasIssuedBall(id)) return holdingIssuedBall(player);
        var inventory = player.getInventory();
        var occupant = inventory.getItem(BALL_SLOT);
        if (!occupant.isEmpty() && !occupant.is(HD2WeaponItems.STRATAGEM_BALL.get())) {
            int free = BALL_SLOT + 1;
            while (free < inventory.items.size() && !inventory.getItem(free).isEmpty()) free++;
            if (free == inventory.items.size()) return false;
            inventory.setItem(free, occupant);
        }
        var ball = new ItemStack(HD2WeaponItems.STRATAGEM_BALL.get());
        var state = peek(id);
        String pending = state == null ? "" : String.valueOf(state.pendingId());
        if ("hd2weapons:resupply".equals(pending)) {
            net.minecraft.world.item.component.CustomData.update(
                    net.minecraft.core.component.DataComponents.CUSTOM_DATA, ball,
                    tag -> tag.putBoolean("hd2_supply", true));
        } else if (BeaconSignals.isBlueBall(pending)) {
            net.minecraft.world.item.component.CustomData.update(
                    net.minecraft.core.component.DataComponents.CUSTOM_DATA, ball,
                    tag -> tag.putBoolean("hd2_blue", true));
        }
        RETURN_SLOT.put(id, inventory.selected);
        inventory.setItem(BALL_SLOT, ball);
        syncSlot(player, BALL_SLOT);
        return true;
    }

    /** Respect a deliberate weapon switch while the ball was ready. Never write into that weapon. */
    public static void reclaimBall(ServerPlayer player) {
        if (player == null) return;
        Integer previous = RETURN_SLOT.remove(player.getUUID());
        if (previous == null) return;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (inventory.getItem(slot).is(HD2WeaponItems.STRATAGEM_BALL.get()))
                inventory.setItem(slot, ItemStack.EMPTY);
        }
        syncSlot(player, inventory.selected == BALL_SLOT ? previous : inventory.selected);
    }

    private static void syncSlot(ServerPlayer player, int slot) {
        var inventory = player.getInventory();
        boolean changed = inventory.selected != slot;
        inventory.selected = slot;
        inventory.setChanged();
        if (player.connection == null || !player.connection.isAcceptingMessages()) return;
        player.inventoryMenu.broadcastChanges();
        if (changed) player.connection.send(new ClientboundSetCarriedItemPacket(slot));
    }

    public static void reclaimBallOnLeave(UUID playerId) {
        RETURN_SLOT.remove(playerId);
    }

    // ------------------------------------------------------------------ 呼叫

    static void registerCall(StratagemCall call) {
        ACTIVE_CALLS.put(call.callInstanceId(), call);
        callsCreated++;
    }

    /** 按 {@code callInstanceId} 取进行中的 call。查不到 = 不存在 / 已结束。 */
    public static StratagemCall call(UUID callInstanceId) {
        return callInstanceId == null ? null : ACTIVE_CALLS.get(callInstanceId);
    }

    /**
     * 结束一次呼叫并把它从表里摘掉。
     * <p>
     * ⚠️⚠️ <b>这是唯一的活动表移除点，所以"两份状态表"必须在这里一起清。</b>
     * <p>
     * 战备有两张表描述"一次呼叫在不在飞"：全局的 {@code ACTIVE_CALLS}（这里）
     * 和每玩家的 {@code activeCallIds}（并发名额 + 阶段）。旧版只清前者 ——
     * 而 {@code cancelCall} 的调用点散在四处（服务端取消、信标丢失、死亡/换维度、
     * 世界卸载），**每一个都得记得手动补一句**。r13 只补了其中一个，
     * 另外两个（死亡/换维度、世界卸载）就一直漏着：
     * <p>
     * <pre>
     *   activeCallIds 里留下幽灵
     *   → clearTransient() 见到集合非空 → 阶段 = CALLING_IN（不是 IDLE）
     *   → 客户端 displayPhase() 永远 CALLING_IN → 面板被自动顶开
     *   → 再按键只发 cancel 不发 begin → 再也进不了 INPUTTING
     *   → 只能重进服务器（forgetPlayer 删掉整条记录）才恢复
     * </pre>
     * <p>
     * 放在这里而不是各个调用点，是因为"靠每个调用点记得补"这件事已经被证明会漏。
     */
    static StratagemCall finishCall(UUID callInstanceId, boolean completed) {
        // 这次呼叫不管怎么结束，没发射的弹幕波都不该再打了。
        StratagemBarrage.cancelFor(callInstanceId);
        StratagemCall call = ACTIVE_CALLS.remove(callInstanceId);
        if (call == null) {
            return null;
        }
        // 另一张表（每玩家的）也一起摘掉 —— 见上面的长注释。
        StratagemPlayerState owner = PLAYERS.get(call.ownerId());
        if (owner != null) {
            owner.removeActiveCall(callInstanceId);
        }
        if (completed) {
            callsCompleted++;
            // ACTIVE_CALLS.remove above gives one notification per resolved call, never per shell.
            if (call.playerOwned()) {
                try {
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new StratagemCompletedEvent(call));
                } catch (RuntimeException ex) {
                    HD2Weapons.logger().warn("[HD2Weapons] completion listener failed for {}", callInstanceId, ex);
                }
            }
        } else {
            callsCancelled++;
        }
        return call;
    }

    /**
     * 取消一次呼叫：移除信标 + 结束 call。不触发冷却。
     * <p>
     * "取消不掉冷却"是明确的设计决定（POC 阶段）：误投一次就被罚 30 秒，
     * 在还没实机调过手感之前是过度惩罚。载荷一旦执行过就不再可取消。
     */
    static StratagemCall cancelCall(UUID callInstanceId, String why) {
        StratagemCall call = ACTIVE_CALLS.get(callInstanceId);
        if (call == null) {
            return null;
        }
        removeBeacon(call, why);
        return finishCall(callInstanceId, false);
    }

    /** 把 call 的信标实体摘掉（如果还在）。 */
    private static void removeBeacon(StratagemCall call, String why) {
        ServerLevel level = levelOf(call);
        if (level == null || call.beaconEntityId() < 0) {
            return;
        }
        Entity beacon = level.getEntity(call.beaconEntityId());
        if (beacon != null) {
            HD2Weapons.logger().debug("[HD2Weapons] stratagem call {} - removing beacon {} ({})",
                    call.callInstanceId(), call.beaconEntityId(), why);
            beacon.discard();
        }
    }

    /**
     * 当前世界时间（主世界 tick）。拿不到（服务端还没起 / 已经停了）返回 -1，
     * 调用方按"没有可比较的时间"处理。
     *
     * <p>⚠️ <b>战备的一切计时都必须用这一个钟。</b> 2026-10-03 实机抓到的原 bug：
     * {@code StratagemService} 写的是 {@code player.serverLevel().getGameTime()}（**玩家所在
     * 维度**的钟），而 {@link #tick} 判寿命用的是主世界的钟 —— 任务世界每次新建、
     * gameTime 从 0 起，而主世界的钟跨重启累积（实测 worker-01 = 420791），
     * 于是 {@code 420791 - 0 > 2400}，**战备一丢出去就被判"超过寿命"取消**。
     *
     * <p>同一个混钟还导致冷却双向错乱：在任务世界冷却 80 秒，回大厅立刻"冷却结束"
     * （负差）；在大厅冷却，进任务世界就锁成几小时。
     *
     * <p>判据：一个 deadline 只要可能与"上一次是在别的维度/世界写的"相比，就必须用这个钟。
     *
     * <p><b>例外（刻意保留各自维度的钟）</b>：地火 {@code StratagemGroundFire} 的熄灭、
     * 自毁光源 {@code TemporaryLightBlockEntity} 的 {@code removeAtTick} —— 它们的写入与读取
     * 都发生在**同一个维度内**，且光源的到期 tick 存在方块 NBT 里、跨重启可读，
     * 换成主世界钟反而会让存档里的值和判据对不上。见 {@code StratagemGroundFire.tick} 的注释。
     */
    public static long now() {
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks
                .getCurrentServer();
        return server == null ? -1L : server.overworld().getGameTime();
    }

    /**
     * 这条记录保留到哪个 tick。
     * <p>
     * 下限是 {@link StratagemPlayerState#RETAIN_WINDOW_TICKS}；再按**实际还挡着的
     * 冷却**放宽 —— 这样以后有人加一个更长的冷却时，不用回来改常量。
     * <p>
     * ⚠️ 刻意**不读** charges / nextRechargeTick：那些是惰性求值的，纯读判不出
     * "已回满但还没结算"。第一版就是这么写错的（附录 R.5）。
     * 这个方法的输出是一个**绝对的 tick**，之后所有判断都只比时间 ——
     * 判据因此与任何惰性状态解耦。
     *
     * @return 截止 tick；拿不到时间（服务端没起）返回 {@code Long.MIN_VALUE}（= 不保留）
     */
    private static long retainUntil(StratagemPlayerState state, long now) {
        if (now < 0L) {
            return Long.MIN_VALUE;
        }
        long until = now + StratagemPlayerState.RETAIN_WINDOW_TICKS;
        for (ResourceLocation id : state.equipped()) {
            StratagemDefinition def = StratagemRegistry.get(id);
            if (def != null) {
                until = Math.max(until, now + state.remainingGateTicks(def, now));
            }
        }
        return until;
    }

    /**
     * 清掉"登出后保留、但现在什么都没得记"的记录。**跳过在线玩家。**
     * <p>
     * 由 {@link #tick} 每分钟调一次。这是"表不会无限增长"的兜底：
     * 光靠登出时判断的话，一条"冷却还剩 3 分钟"的记录在冷却结束后会一直躺着，
     * 直到这个玩家下次登录才被清掉。
     */
    private static void pruneRetained(long now) {
        if (PLAYERS.isEmpty()) {
            return;
        }
        java.util.Set<UUID> online = new java.util.HashSet<>();
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks
                .getCurrentServer();
        if (server != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                online.add(player.getUUID());
            }
        }
        int removed = 0;
        java.util.Iterator<Map.Entry<UUID, StratagemPlayerState>> it =
                PLAYERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, StratagemPlayerState> entry = it.next();
            if (online.contains(entry.getKey())) {
                continue;
            }
            if (!entry.getValue().hasAnythingToRemember(now)) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0) {
            HD2Weapons.logger().debug(
                    "[HD2Weapons] pruned {} retained stratagem state(s) - cooldowns all expired",
                    removed);
        }
    }

    /**
     * 按 UUID 找在线玩家。找不到（登出 / 换维度途中）返回 null ——
     * {@link #reclaimBall} 能吃 null，所以调用方不用判。
     */
    public static ServerPlayer online(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks
                .getCurrentServer();
        return server == null ? null : server.getPlayerList().getPlayer(playerId);
    }

    /**
     * 呼叫清空之后，把玩家的会话也复位；**并且把因此作废的那颗球收回来**。
     * <p>
     * <b>为什么复位时要收球。</b> 会话从 {@code READY_TO_THROW} 被复位，意味着手上那颗球
     * 已经没有任何服务端状态支撑它（投不出去），而客户端在"主手是球"时会拦掉左键与右键
     * —— 玩家既打不了怪也挖不了方块。
     * <p>
     * <b>反过来，只有真的复位了才收球。</b> 玩家完全可能一边等旧呼叫结束、
     * 一边已经凑好了新战备的码（手上正拿着要投的球）；这时候无条件收球会把他的新呼叫毁掉。
     * 所以判据是"复位前是不是 {@code READY_TO_THROW}"，不是"手上有没有球"。
     *
     * @return 是否真的复位了
     */
    static boolean resetSessionIfIdle(StratagemPlayerState state) {
        if (state == null || state.activeCallCount() > 0) {
            return false;
        }
        boolean wasReady = state.phase() == StratagemPhase.READY_TO_THROW;
        state.clearTransient();
        if (wasReady) {
            reclaimBall(online(state.playerId()));
        }
        return true;
    }

    /** 现查 call 所在的世界。查不到（世界没了 / 服务端停了）返回 null，调用方按"已经没了"处理。 */
    public static ServerLevel levelOf(StratagemCall call) {
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks
                .getCurrentServer();
        if (server == null) {
            return null;
        }
        ResourceKey<Level> key = call.levelKey();
        return key == null ? null : server.getLevel(key);
    }

    // ------------------------------------------------------------------ 每 tick

    /**
     * 只遍历进行中的呼叫。没有玩家扫描，没有定义表扫描，没有文件 IO。
     */
    public static void tick(MinecraftServer server) {
        long now = server.overworld().getGameTime();
        // 每分钟清一次"登出后保留的冷却记录"里已经过期的条目。
        // 用 now % N 而不是 server.getTickCount()：语义一样，且不依赖额外的 API。
        if (now % RETAIN_PRUNE_INTERVAL == 0L) {
            pruneRetained(now);
        }
        if (ACTIVE_CALLS.isEmpty()) {
            return;
        }
        List<UUID> stale = null;
        List<UUID> dueUtility = null;
        List<UUID> settled = null;
        for (StratagemCall call : ACTIVE_CALLS.values()) {
            if (now - call.createdTick() > MAX_CALL_LIFETIME_TICKS) {
                (stale = lazy(stale)).add(call.callInstanceId());
                HD2Weapons.logger().warn(
                        "[HD2Weapons] stratagem call {} exceeded the {} tick lifetime cap - "
                                + "cancelling", call.callInstanceId(), MAX_CALL_LIFETIME_TICKS);
                continue;
            }
            ServerLevel level = server.getLevel(call.levelKey());
            if (level == null) {
                (stale = lazy(stale)).add(call.callInstanceId());
                HD2Weapons.logger().warn(
                        "[HD2Weapons] stratagem call {} - its level is gone, cancelling",
                        call.callInstanceId());
                continue;
            }
            if (call.landed()) {
                if (!call.playerOwned() && call.executed()) {
                    // The physical shell arms damage entities; they detonate on their own ticks.
                    if (level.getEntity(call.directImpactEntityId()) == null
                            && level.getEntity(call.blastImpactEntityId()) == null) {
                        (settled = lazy(settled)).add(call.callInstanceId());
                    }
                    continue;
                }
                if (call.payload().kind() == StratagemPayloadDefinition.Kind.UTILITY) {
                    if (call.due(now)) {
                        (dueUtility = lazy(dueUtility)).add(call.callInstanceId());
                    }
                    continue;
                }
                // 落地之后要盯的是**炮弹**：它才是载荷的触发者。
                //
                // ⚠️ **不能用「第一发不见了」来判**。弹幕第一发落地之后，后面还有 14 发在飞；
                // 旧版拿第一发的 id 去查，第一发一消失就把整个呼叫取消掉 ——
                // 后面 14 发全部变成孤儿（不引爆、不计冷却）。
                // 实测反馈的「只有第一枚有爆炸特效」「一直 0cd」都是这一个 bug。
                //
                // 正确判据：**该来的炮弹全都不在，而且没有还没发射的波**。
                if (call.pendingShells() > 0
                        && !StratagemBarrage.hasPending(call.callInstanceId())
                        && !hasAnyShellAlive(call, level)) {
                    (stale = lazy(stale)).add(call.callInstanceId());
                    HD2Weapons.logger().info(
                            "[HD2Weapons] stratagem call {} - no shell left and no wave pending, "
                                    + "cancelling", call.callInstanceId());
                }
                continue;
            }
            if (call.beaconEntityId() >= 0 && level.getEntity(call.beaconEntityId()) == null) {
                (stale = lazy(stale)).add(call.callInstanceId());
                HD2Weapons.logger().info(
                        "[HD2Weapons] stratagem call {} - beacon {} is gone before landing, "
                                + "cancelling", call.callInstanceId(), call.beaconEntityId());
            }
        }
        if (dueUtility != null) {
            for (UUID id : dueUtility) {
                StratagemCall call = ACTIVE_CALLS.get(id);
                if (call == null) continue;
                ServerLevel level = server.getLevel(call.levelKey());
                if (level != null) {
                    StratagemService.resolveUtilityCall(call, level, now);
                }
            }
        }
        if (settled != null) {
            for (UUID id : settled) finishCall(id, true);
        }
        if (stale == null) {
            return;
        }
        for (UUID id : stale) {
            StratagemCall call = finishCall(id, false);
            if (call != null) {
                // 把玩家的阶段也复位，否则会卡在 BEACON_ACTIVE 上再也叫不出东西。
                StratagemPlayerState state = PLAYERS.get(call.ownerId());
                if (state != null) {
                    // 从活动集合里摘掉这一次；还有别的在飞就保留阶段。
                    state.removeActiveCall(id);
                    resetSessionIfIdle(state);
                }
            }
        }
    }

    /**
     * 这次呼叫的炮弹还有没有活着的。
     * <p>
     * 放在这里而不是 {@code StratagemCall} 上：那个类是离线自测的 JDK-only 子集，
     * 不能出现 {@code ServerLevel}。
     */
    private static boolean hasAnyShellAlive(StratagemCall call, ServerLevel level) {
        for (int id : call.shellIds()) {
            if (level.getEntity(id) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * 自愈：把玩家状态里那些**在活动表里已经不存在的呼叫 id** 摘掉。
     * <p>
     * <b>为什么需要这个。</b> {@code activeCallIds} 是个集合，任何一条"呼叫被移除但没走到
     * {@code finishCall}"的路径（外部 /kill、区块卸载、异常）都会在里面留下一个幽灵条目。
     * 幽灵条目会让 {@code canStartAnotherCall()} 慢慢被占满，最终表现为
     * 「明明没有战备在执行，却说已有一次呼叫在进行中」（实测反馈）。
     * <p>
     * 以**活动表为准**做一次对齐，是这里最省事也最可靠的做法 —— 活动表是权威。
     */
    public static void pruneGhostCalls(StratagemPlayerState state) {
        if (state.activeCallCount() == 0) {
            return;
        }
        for (UUID id : java.util.List.copyOf(state.activeCallIds())) {
            if (call(id) == null) {
                state.removeActiveCall(id);
                HD2Weapons.logger().info(
                        "[HD2Weapons] pruned ghost stratagem call {} from player state", id);
            }
        }
        if (state.activeCallCount() == 0) {
            resetSessionIfIdle(state);
        }
    }

    private static List<UUID> lazy(List<UUID> list) {
        return list == null ? new ArrayList<>(2) : list;
    }

    // ------------------------------------------------------------------ 清理与计数

    /** 服务端停止 / 世界卸载：整表清空。 */
    public static void clearAll(String why) {
        int players = PLAYERS.size();
        int calls = ACTIVE_CALLS.size();
        for (UUID id : List.copyOf(RETURN_SLOT.keySet())) reclaimBall(online(id));
        RETURN_SLOT.clear();
        PLAYERS.clear();
        ACTIVE_CALLS.clear();
        if (players > 0 || calls > 0) {
            HD2Weapons.logger().info(
                    "[HD2Weapons] stratagem runtime cleared ({} player state(s), {} active call(s)) "
                            + "- {}", players, calls, why);
        }
    }

    public static int activeCallCount() {
        return ACTIVE_CALLS.size();
    }

    /** 已经生成了信标的 call 数。 */
    public static int activeBeaconCount() {
        int n = 0;
        for (StratagemCall call : ACTIVE_CALLS.values()) {
            if (call.beaconEntityId() >= 0) {
                n++;
            }
        }
        return n;
    }

    public static long callsCreated() {
        return callsCreated;
    }

    public static long callsCompleted() {
        return callsCompleted;
    }

    public static long callsCancelled() {
        return callsCancelled;
    }

    /** 所有进行中的 call，用于命令输出与诊断。 */
    public static List<StratagemCall> activeCalls() {
        return List.copyOf(ACTIVE_CALLS.values());
    }
}
