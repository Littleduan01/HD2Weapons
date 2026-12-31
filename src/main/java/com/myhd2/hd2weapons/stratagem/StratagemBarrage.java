package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.entity.OrbitalShellEntity;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * 弹幕的**波次调度**。
 * <p>
 * <b>为什么需要它。</b> 实测反馈："380 是有好几轮的，不是一轮"。
 * 第一版把 15 发**同时**发射、只把到达时间错开 —— 结果是 15 发被拉成一串，
 * 玩家看到的是一串炮弹连成一条线（实测反馈的"炮弹之间有一条线连着他们"），
 * 而不是一波一波砸下来。
 * <p>
 * 正确做法是**每一波各自发射**：一波 5 发同时出发、同时到达（形成一小片覆盖），
 * 隔一段时间再下一波。这样每一波是紧凑的一簇，波与波之间才有间隔。
 * <p>
 * <b>只存 UUID 与 Vec3，不持 Entity / ServerLevel 强引用</b>（项目运行时纪律）。
 * 发射时才去查当前的活动 call。
 */
public final class StratagemBarrage {

    /**
     * 待发射的一波。
     *
     * @param callId      属于哪次呼叫
     * @param dimension   在哪个维度
     * @param shots       这一波每一发的（落点 + 飞行时间）
     * @param fireAtTick  什么时候发射
     */
    private record Wave(UUID callId, ResourceKey<Level> dimension,
                        List<Shot> shots, long fireAtTick) {
    }

    /**
     * 一发炮弹的发射计划。
     * <p>
     * <b>为什么每发要各自的飞行时间。</b> 实测反馈「每一轮的炮弹也不是同时落下的」——
     * 同一波里的 3 发要按 1 秒的节奏依次落地，而不是一起砸下来。
     * 落点也各自不同（波内还有随机散布，见 {@code StratagemService.scatter}）。
     *
     * @param target      落点
     * @param flightTicks 飞行时间
     */
    public record Shot(Vec3 target, int flightTicks) {
    }

    private static final List<Wave> QUEUE = new ArrayList<>();

    private StratagemBarrage() {
    }

    /** 排一波。 */
    public static void schedule(UUID callId, ServerLevel level, List<Shot> shots, long fireAtTick) {
        if (shots.isEmpty()) {
            return;
        }
        QUEUE.add(new Wave(callId, level.dimension(), List.copyOf(shots), fireAtTick));
    }

    /** 这次呼叫还有没有没发射的波。 */
    public static boolean hasPending(UUID callId) {
        for (Wave wave : QUEUE) {
            if (wave.callId().equals(callId)) {
                return true;
            }
        }
        return false;
    }

    /** 每服务端 tick 调一次，把到点的波打出去。 */
    public static void tick(MinecraftServer server) {
        if (QUEUE.isEmpty()) {
            return;
        }
        Iterator<Wave> it = QUEUE.iterator();
        while (it.hasNext()) {
            Wave wave = it.next();
            ServerLevel level = server.getLevel(wave.dimension());
            if (level == null) {
                // 维度没了（世界卸载）—— 这一波作废，呼叫会在别处被收掉。
                it.remove();
                continue;
            }
            // ⚠️ ONE CLOCK: fireAtTick comes from StratagemRuntime.now() at schedule time, so it
            // must be compared against the same clock. Comparing it with THIS dimension's
            // getGameTime() worked only while the two happened to be equal (i.e. in the
            // overworld); in a mission world it would have parked every wave for hours.
            if (StratagemRuntime.now() < wave.fireAtTick()) {
                continue;
            }
            StratagemCall call = StratagemRuntime.call(wave.callId());
            if (call == null) {
                it.remove();
                continue;
            }
            if (MissionDestroyerPresence.awaitingMuzzle(level, call.ownerId())) {
                continue;
            }
            it.remove();
            fire(level, call, wave);
        }
    }

    private static void fire(ServerLevel level, StratagemCall call, Wave wave) {
        Vec3 target = new Vec3(call.landingX(), call.landingY(), call.landingZ());
        Vec3 origin = StratagemService.launchOrigin(level, call, target);
        for (Shot shot : wave.shots()) {
            OrbitalShellEntity shell = OrbitalShellEntity.launch(
                    level, origin, shot.target(), shot.flightTicks(), call);
            call.addShellId(shell.getId());
        }
        HD2Weapons.logger().debug("[HD2Weapons] barrage wave fired: call={} {} shell(s)",
                wave.callId(), wave.shots().size());
    }

    /** 取消某次呼叫还没发射的波。 */
    public static void cancelFor(UUID callId) {
        QUEUE.removeIf(wave -> wave.callId().equals(callId));
    }

    /** 服务端停止：整表清空。 */
    public static void clearAll(String why) {
        if (!QUEUE.isEmpty()) {
            HD2Weapons.logger().info(
                    "[HD2Weapons] {} pending barrage wave(s) dropped - {}", QUEUE.size(), why);
            QUEUE.clear();
        }
    }
}
