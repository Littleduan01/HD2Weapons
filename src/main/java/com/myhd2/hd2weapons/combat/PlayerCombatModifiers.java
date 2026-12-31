package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared combat modifier bridge between HD2Mission (limb injuries / dive inertia)
 * and HD2Weapons TaCZ Mixins. Stores only UUIDs and immutable value snapshots;
 * never holds Entity or Level references.
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID)
public final class PlayerCombatModifiers {

    /** Immutable dive inertia snapshot for a single player (blocks/tick). */
    public record DiveVelocity(double x, double y, double z, long expiresAtMs) {
        public static final DiveVelocity NONE = new DiveVelocity(0, 0, 0, 0);

        public boolean active(long nowMs) {
            return nowMs <= expiresAtMs;
        }
    }

    /** Extra velocity fraction added on top of TaCZ's built-in deltaMovement transfer. */
    public static final double DEFAULT_DIVE_EXTRA_VECTOR = 1.0D;
    /** Minimum directional speed multiplier applied while diving (so slow launchers like Ultimatum gain range). */
    public static final float DEFAULT_DIVE_SPEED_FLOOR = 1.25F;
    private static final long DIVE_TTL_MS = 350L;

    private static final Map<UUID, DiveVelocity> DIVING = new ConcurrentHashMap<>();
    private static final Map<UUID, Float> SERVER_RECOIL = new ConcurrentHashMap<>();
    private static final Map<UUID, Float> SERVER_ERGO = new ConcurrentHashMap<>();

    // Local-client multipliers read by client-only Mixins.
    private static volatile float localRecoilFactor = 1.0F;
    private static volatile float localErgonomicsFactor = 1.0F;
    private static volatile float diveSpeedFloor = DEFAULT_DIVE_SPEED_FLOOR;
    private static volatile double diveExtraVector = DEFAULT_DIVE_EXTRA_VECTOR;

    private PlayerCombatModifiers() {}

    public static void setLocalLimbFactors(float recoilFactor, float ergonomicsFactor) {
        localRecoilFactor = clamp(recoilFactor, 0.5F, 4.0F);
        localErgonomicsFactor = clamp(ergonomicsFactor, 0.2F, 2.0F);
    }

    public static float localRecoilFactor() {
        return localRecoilFactor;
    }

    public static float localErgonomicsFactor() {
        return localErgonomicsFactor;
    }

    public static void configureDiveBoost(float speedFloorMultiplier, double extraVectorScale) {
        diveSpeedFloor = clamp(speedFloorMultiplier, 1.0F, 3.0F);
        diveExtraVector = Math.max(0.0D, Math.min(3.0D, extraVectorScale));
    }

    public static void setServerLimbFactors(UUID playerId, float recoilFactor, float ergonomicsFactor) {
        if (playerId == null) return;
        float r = clamp(recoilFactor, 0.5F, 4.0F);
        float e = clamp(ergonomicsFactor, 0.2F, 2.0F);
        if (r == 1.0F) SERVER_RECOIL.remove(playerId);
        else SERVER_RECOIL.put(playerId, r);
        if (e == 1.0F) SERVER_ERGO.remove(playerId);
        else SERVER_ERGO.put(playerId, e);
    }

    public static float serverRecoilFactor(UUID playerId) {
        return playerId == null ? 1.0F : SERVER_RECOIL.getOrDefault(playerId, 1.0F);
    }

    public static float serverErgonomicsFactor(UUID playerId) {
        return playerId == null ? 1.0F : SERVER_ERGO.getOrDefault(playerId, 1.0F);
    }

    public static void setDiving(UUID playerId, boolean active, double vx, double vy, double vz) {
        if (playerId == null) return;
        if (!active) {
            DIVING.remove(playerId);
            return;
        }
        DIVING.put(playerId, new DiveVelocity(vx, vy, vz, System.currentTimeMillis() + DIVE_TTL_MS));
    }

    public static DiveVelocity activeDive(UUID playerId) {
        if (playerId == null) return DiveVelocity.NONE;
        DiveVelocity state = DIVING.get(playerId);
        if (state == null) return DiveVelocity.NONE;
        if (!state.active(System.currentTimeMillis())) {
            DIVING.remove(playerId, state);
            return DiveVelocity.NONE;
        }
        return state;
    }

    /**
     * Pure helper: computes boosted projectile velocity when fired during LAUNCH/AIR/SLIDE.
     * TaCZ already adds shooter.getDeltaMovement() once; this applies the configurable
     * extra inertia vector and floor speed multiplier.
     */
    public static Vec3 boostVelocity(Vec3 baseVelocity, DiveVelocity dive, float floorMult, double extraVec) {
        if (dive == null || baseVelocity == null) return baseVelocity;
        Vec3 boosted = baseVelocity.scale(floorMult);
        return boosted.add(dive.x() * extraVec, Math.max(0.0D, dive.y()) * extraVec, dive.z() * extraVec);
    }

    public static void applyDiveBulletBoost(Entity bullet, Entity shooter) {
        if (bullet == null || shooter == null) return;
        DiveVelocity dive = activeDive(shooter.getUUID());
        if (dive == DiveVelocity.NONE) return;
        Vec3 current = bullet.getDeltaMovement();
        Vec3 next = boostVelocity(current, dive, diveSpeedFloor, diveExtraVector);
        bullet.setDeltaMovement(next);
    }

    /** Apply dive velocity boost to a thrown grenade velocity vector. */
    public static Vec3 applyDiveGrenadeBoost(UUID throwerId, Vec3 baseVelocity) {
        DiveVelocity dive = activeDive(throwerId);
        if (dive == DiveVelocity.NONE) return baseVelocity;
        return boostVelocity(baseVelocity, dive, diveSpeedFloor, diveExtraVector);
    }

    public static void clearPlayer(UUID playerId) {
        if (playerId == null) return;
        DIVING.remove(playerId);
        SERVER_RECOIL.remove(playerId);
        SERVER_ERGO.remove(playerId);
    }

    public static void clearLocal() {
        localRecoilFactor = 1.0F;
        localErgonomicsFactor = 1.0F;
    }

    public static void clearAll() {
        DIVING.clear();
        SERVER_RECOIL.clear();
        SERVER_ERGO.clear();
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        clearPlayer(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        clearAll();
    }

    private static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v)) return 1.0F;
        return Math.max(lo, Math.min(hi, v));
    }
}
