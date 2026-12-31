package com.myhd2.hd2weapons.stratagem.entity;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.registry.HD2WeaponEntities;
import com.myhd2.hd2weapons.stratagem.MissionDestroyerPresence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/** Stationary, non-colliding ship with a server-authoritative owner and cannon position. */
public class SuperDestroyerEntity extends Entity {

    /** 默认巡航高度（玩家脚上方多少格）。够高才像"在轨道上"，又不至于超出渲染距离。 */
    public static final double DEFAULT_ALTITUDE = 120.0D;

    private UUID ownerId;
    private boolean missionResident;
    /** Height offset used by the destroyer altitude debug command. */
    private double altitude = DEFAULT_ALTITUDE;
    private float hullYaw;

    // this-escape：构造器里调 setNoGravity。这个方法在 Entity 上不是 final，
    // 严格讲子类重写它时会在子类初始化完成前被调用。这两个类都不打算被继承，
    // 而且真正需要 noGravity 的时机是 addFreshEntity 之后 —— 见调用点。
    // 加抑制而不是把 setNoGravity 挪出去：Entity 的 noGravity 只有 setter，
    // 没有别的写法。项目规范要求"零新警告"，所以显式标注。
    @SuppressWarnings("this-escape")
    public SuperDestroyerEntity(EntityType<? extends SuperDestroyerEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    /**
     * 在某个玩家上空生成一条船，**之后它就停在那儿不动**。
     * <p>
     * 生成位置直接就是目标位置（不是 (0,0,0) 再飞过来）—— 否则第一帧会在世界原点
     * 闪一下，而且炮弹可能从原点方向飞过来。
     */
    public static SuperDestroyerEntity summonFor(ServerLevel level, ServerPlayer owner,
                                                 double altitude) {
        Vec3 target = owner.position().add(0.0D, altitude, 0.0D);
        SuperDestroyerEntity ship = summonAt(level, owner.getUUID(), target, owner.getYRot(),
                altitude, false);
        if (ship == null) {
            throw new IllegalStateException("super destroyer spawn refused");
        }
        HD2Weapons.logger().info("[HD2Weapons] super destroyer summoned above {} at y={}",
                owner.getName().getString(), String.format("%.1f", target.y));
        return ship;
    }

    public static SuperDestroyerEntity summonResident(ServerLevel level, UUID ownerId,
                                                       Vec3 anchor, float yaw) {
        SuperDestroyerEntity ship = summonAt(level, ownerId, anchor, yaw, DEFAULT_ALTITUDE, true);
        if (ship != null) {
            HD2Weapons.logger().info("[HD2Weapons] mission super destroyer for {} anchored at {} in {}",
                    ownerId, anchor, level.dimension().location());
        }
        return ship;
    }

    private static SuperDestroyerEntity summonAt(ServerLevel level, UUID ownerId, Vec3 target,
                                                 float yaw, double altitude, boolean resident) {
        SuperDestroyerEntity ship = new SuperDestroyerEntity(HD2WeaponEntities.SUPER_DESTROYER.get(), level);
        ship.ownerId = ownerId;
        ship.missionResident = resident;
        ship.altitude = altitude;
        ship.setPos(target.x, target.y, target.z);
        ship.hullYaw = yaw;
        ship.setYRot(ship.hullYaw);
        return level.addFreshEntity(ship) ? ship : null;
    }

    /** Adopt a saved or manually spawned ship belonging to the same mission owner. */
    public void anchorAsResident(Vec3 anchor, float yaw) {
        this.missionResident = true;
        this.altitude = DEFAULT_ALTITUDE;
        this.hullYaw = yaw;
        this.setYRot(yaw);
        this.setPos(anchor.x, anchor.y, anchor.z);
    }

    public boolean isMissionResident() {
        return missionResident;
    }

    @Override
    public boolean shouldBeSaved() {
        // Temporary mission worlds reconstruct their fleet on entry and keep live ships ticketed.
        return !missionResident && super.shouldBeSaved();
    }

    /**
     * 找某个呼叫者头顶那条船。
     * <p>
     * 用**有界半径查询**，不是全世界扫描；而且只在发射炮弹时跑一次，不是每 tick。
     *
     * @param around 呼叫者的位置
     * @param radius 查询半径；必须大于巡航高度，否则找不到头顶的船
     */
    public static SuperDestroyerEntity findNear(ServerLevel level, Vec3 around, UUID ownerId,
                                                double radius) {
        if (ownerId == null) {
            return null;
        }
        SuperDestroyerEntity resident = MissionDestroyerPresence.residentShip(level, ownerId);
        if (resident != null) {
            return resident;
        }
        List<SuperDestroyerEntity> found = level.getEntitiesOfClass(SuperDestroyerEntity.class,
                net.minecraft.world.phys.AABB.ofSize(around, radius * 2, radius * 2, radius * 2),
                ship -> ownerId.equals(ship.ownerId));
        return found.isEmpty() ? null : found.get(0);
    }

    /** 炮口位置：舰体前下方一点。炮弹就是从这里生成的。 */
    public Vec3 cannonPosition() {
        return cannonAt(position(), getYRot());
    }

    public static Vec3 cannonAt(Vec3 hullPosition, float yaw) {
        double yawRad = Math.toRadians(yaw);
        // 本地偏移 (0, -3, 10) 绕 Y 轴旋转。+Z 是船头方向（与网格长轴一致）。
        double ox = 10.0D * Math.sin(yawRad);
        double oz = 10.0D * Math.cos(yawRad);
        return hullPosition.add(ox, -3.0D, oz);
    }

    public UUID ownerId() {
        return ownerId;
    }

    public double altitude() {
        return altitude;
    }

    public void setAltitude(double altitude) {
        this.altitude = altitude;
    }

    // ------------------------------------------------------------------ 实体样板

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // 位置 / 朝向走原版同步，没有额外字段。
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        // 它在 120 格高空，默认可见距离会把它裁掉。
        return distanceSqr < 512.0D * 512.0D;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.hasUUID("Hd2ShipOwner")) {
            ownerId = tag.getUUID("Hd2ShipOwner");
        }
        altitude = tag.contains("Hd2ShipAltitude")
                ? tag.getDouble("Hd2ShipAltitude") : DEFAULT_ALTITUDE;
        hullYaw = tag.getFloat("Hd2ShipYaw");
        this.setYRot(hullYaw);
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        if (ownerId != null) {
            tag.putUUID("Hd2ShipOwner", ownerId);
        }
        tag.putDouble("Hd2ShipAltitude", altitude);
        tag.putFloat("Hd2ShipYaw", hullYaw);
    }
}
