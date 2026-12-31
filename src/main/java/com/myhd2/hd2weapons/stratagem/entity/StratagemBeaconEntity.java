package com.myhd2.hd2weapons.stratagem.entity;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.BeaconSignals;
import com.myhd2.hd2weapons.stratagem.BeaconSurface;
import com.myhd2.hd2weapons.stratagem.StratagemCall;
import com.myhd2.hd2weapons.stratagem.StratagemRuntime;
import com.myhd2.hd2weapons.stratagem.StratagemPayloadDefinition;
import com.myhd2.hd2weapons.stratagem.StratagemService;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import javax.annotation.Nullable;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * 战备信标。
 * <p>
 * <b>为什么是一个真实体，而不是"服务端存个坐标 + 自己发包"。</b>
 * 说"能用 vanilla entity sync 的不要重复造协议"。信标需要：
 * 被客户端看见、位置随飞行更新、落地后停住。这三件事原版实体同步全都免费提供，
 * 自己造一套就是再造一遍坐标流（而 §17 同时禁止"每 tick 发 beacon 坐标"）。
 * <p>
 * <b>落点由服务端决定，且客户端无法影响。</b> 飞行用的是原版投掷物物理
 * （{@link ThrowableItemProjectile} 的积分 + 方块碰撞），全部在服务端跑；
 * 客户端那份拷贝只是被同步的副本。客户端从来没有机会说"我想让它落在哪"——
 * 上行 payload 里根本没有坐标字段（见 {@code StratagemInputPayload}）。
 * <p>
 * <b>落地后不积分运动。</b> 落地时把位置钉在碰撞点上并停掉物理积分。
 * 不这么做的话：服务端位置不再变化 → 不再发位置包 → 客户端的本地物理继续积分
 * → 信标在客户端慢慢沉进地里。所以"已落地"是一个<b>同步字段</b>，
 * 两端看到同一个值，两端同时停。
 * <p>
 * 补给和支援装备额外检测载体声明的背部表面。其他类型沿用方块弹道。
 */
public class StratagemBeaconEntity extends ThrowableItemProjectile {

    /** 落地后的滞留时间：载荷炸完再留一会儿，让玩家看见信标还在那儿。 */
    public static final int LINGER_TICKS = 30;

    /** 飞行超时：8 秒。扔进虚空或者卡在什么地方时的兜底。 */
    public static final int MAX_FLIGHT_TICKS = 20 * 8;

    /**
     * 落地后的寿命上限（兜底）。
     * <p>
     * 正常情况下由 {@code impactAfterTicks + LINGER_TICKS} 决定什么时候消失；
     * 这个只是防止"炮弹被外力干掉、呼叫被收掉"时信标永远留在原地。
     * 380mm 弹幕要 440 tick，所以给到 60 秒。
     */
    public static final int MAX_LANDED_TICKS = 20 * 60;

    /** 投掷初速（格/tick）。比雪球(1.5)慢一点，落点更可预测。 */
    private static final double THROW_SPEED = 1.15D;

    /** 是否已落地。**同步字段** —— 见类注释里"落地后不积分运动"那一段。 */
    private static final EntityDataAccessor<Boolean> DATA_LANDED =
            SynchedEntityData.defineId(StratagemBeaconEntity.class, EntityDataSerializers.BOOLEAN);

    /**
     * 这个信标属于哪个战备。
     * <p>
     * 同步出去是为了**准星对准光柱时能显示图标与名称** —— 那件事发生在客户端，
     * 而客户端不加载战备定义表（刻意的，见 {@code StratagemRegistry} 的类注释）。
     * 所以"是谁"必须由信标自己带过来。
     */
    private static final EntityDataAccessor<String> DATA_STRATAGEM_ID =
            SynchedEntityData.defineId(StratagemBeaconEntity.class, EntityDataSerializers.STRING);

    /**
     * 落地后到打击生效还有多少 tick。
     * <p>
     * <b>只在落地那一刻写一次，不是每 tick 更新。</b> 客户端看到 {@link #DATA_LANDED}
     * 翻成 true 时记下自己的 tick，然后本地倒计时 —— 每 tick 同步一个数字就变成
     * "每 tick 全量同步冷却"了（禁止）。
     */
    private static final EntityDataAccessor<Integer> DATA_IMPACT_TICKS =
            SynchedEntityData.defineId(StratagemBeaconEntity.class, EntityDataSerializers.INT);

    /** 属于哪一次呼叫。服务端专用，不同步（客户端不需要知道，也不该知道）。 */
    private UUID callInstanceId;

    /**
     * 落地后还要等多少 tick 才轮到"打击生效"。
     * <p>
     * <b>落地时由 {@link StratagemService} 写回。</b> 这个值就是炮弹的飞行时间
     * （= 定义的 call-in 时间），所以信标会一直留在原地、一直发提示粒子，
     * 直到炮弹落地后才消失 —— 玩家看到的"信标还在闪 → 然后炸了"是同一个计时器。
     */
    private int impactAfterTicks;

    /** 落地后经过的 tick 数。 */
    private int landedTicks;

    public StratagemBeaconEntity(EntityType<? extends StratagemBeaconEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected Item getDefaultItem() {
        // 占位视觉：末地烛是一个细长的发光物，读起来像"地上插了个信标"。
        // 没有使用任何 HD2 原始素材 —— 全部视觉元素均为项目自制或已获许可。
        return Items.END_ROD;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_LANDED, false);
        builder.define(DATA_STRATAGEM_ID, "");
        builder.define(DATA_IMPACT_TICKS, 0);
    }

    // ------------------------------------------------------------------ 生成

    /**
     * 服务端投出一个信标。
     * <p>
     * 速度由服务端从玩家的<b>服务端侧</b>视角算出。客户端送来的任何东西都不参与。
     *
     * @param callInstanceId 这次呼叫的 id，信标靠它回头找 call
     */
    public static StratagemBeaconEntity throwFrom(ServerLevel level, ServerPlayer thrower,
                                                  UUID callInstanceId, String stratagemId) {
        StratagemBeaconEntity beacon = new StratagemBeaconEntity(
                com.myhd2.hd2weapons.registry.HD2WeaponEntities.STRATAGEM_BEACON.get(), level);
        beacon.callInstanceId = callInstanceId;
        beacon.entityData.set(DATA_STRATAGEM_ID, stratagemId == null ? "" : stratagemId);
        beacon.setOwner(thrower);
        beacon.setPos(thrower.getX(), thrower.getEyeY() - 0.1D, thrower.getZ());
        // 掷向玩家视线方向。inaccuracy 给 0：落点要可复现，实机验收里"落点与信标一致"
        // 这条才有意义。带随机散布的话每次都要重新判断"这次偏了是 bug 还是散布"。
        beacon.shootFromRotation(thrower, thrower.getXRot(), thrower.getYRot(), 0.0F,
                (float) THROW_SPEED, 0.0F);
        level.addFreshEntity(beacon);
        return beacon;
    }

    /**
     * Drop a live beacon at the player's feet (death or ragdoll while holding a stratagem ball).
     */
    public static StratagemBeaconEntity dropFrom(ServerLevel level, ServerPlayer owner,
                                                 UUID callInstanceId, String stratagemId) {
        StratagemBeaconEntity beacon = new StratagemBeaconEntity(
                com.myhd2.hd2weapons.registry.HD2WeaponEntities.STRATAGEM_BEACON.get(), level);
        beacon.callInstanceId = callInstanceId;
        beacon.entityData.set(DATA_STRATAGEM_ID, stratagemId == null ? "" : stratagemId);
        beacon.setOwner(owner);
        beacon.setPos(owner.getX(), owner.getY() + 0.9D, owner.getZ());
        double vx = (level.random.nextDouble() - 0.5D) * 0.16D;
        double vz = (level.random.nextDouble() - 0.5D) * 0.16D;
        beacon.setDeltaMovement(vx, 0.12D, vz);
        level.addFreshEntity(beacon);
        return beacon;
    }

    public UUID callInstanceId() {
        return callInstanceId;
    }

    public boolean isLanded() {
        return this.entityData.get(DATA_LANDED);
    }

    public int landedTicks() {
        return landedTicks;
    }

    /** 这个信标属于哪个战备（同步字段，客户端可用）。 */
    public String stratagemId() {
        return this.entityData.get(DATA_STRATAGEM_ID);
    }

    /** 落地后到打击生效的总 tick 数（同步字段）。未落地时为 0。 */
    public int impactTicks() {
        return this.entityData.get(DATA_IMPACT_TICKS);
    }

    // ------------------------------------------------------------------ tick

    @Override
    public void tick() {
        if (isLanded()) {
            // 落地后跟随服务端位置包，不再积分自由飞行。
            // baseTick 仍然要跑 —— 火焰、传送门、tickCount 这些记账都在里面。
            this.baseTick();
            if (!this.level().isClientSide()) {
                tickLanded();
            }
            return;
        }

        if (level() instanceof ServerLevel server && catchSurface(server)) {
            baseTick();
            return;
        }
        super.tick();

        if (this.level().isClientSide()) {
            return;
        }
        if (!this.entityData.get(DATA_LANDED) && this.tickCount > MAX_FLIGHT_TICKS) {
            // 飞太久：扔进虚空 / 卡住 / 区块卸载。通知运行时收掉这次 call，
            // 然后自毁 —— 绝不允许一个信标永远飘着，那会让 call 条目永远留在表里。
            //
            // ⚠️ **这个判定必须只作用于"飞行中"。** 它原来不带落地判断，
            // 于是落地之后照样在 160 tick（8 秒）强杀信标 ——
            // 单发打击（89 + 30 = 119 tick）看不出来，但 380mm 弹幕要 440 tick，
            // 于是"第一轮下来战备球就没了"（实测反馈）。
            // 落地后的寿命由 tickLanded 里的 impactAfterTicks 负责，
            // 另有 MAX_LANDED_TICKS 兜底防止永远留着。
            StratagemService.onBeaconLost(this);
            this.discard();
            return;
        }
        if (this.entityData.get(DATA_LANDED) && this.tickCount > MAX_LANDED_TICKS) {
            // 落地后活了太久还没等到打击 —— 一定是哪里出问题了（炮弹被 /kill、
            // 呼叫被外力收掉）。留个上限，别让信标永久占着。
            this.discard();
        }
    }

    private UUID surfaceOwner;
    private BeaconSurface.Anchor surfaceAnchor;
    private int guideUntil;
    private boolean detached;

    private static boolean podCall(StratagemCall call) {
        if (call == null || call.payload().kind() != StratagemPayloadDefinition.Kind.UTILITY) return false;
        String id = call.definition().id().toString();
        return "hd2weapons:resupply".equals(id) || BeaconSignals.isEquipmentPod(id);
    }

    /** Detect the first back plate hit along the same segment as ThrowableProjectile. */
    private boolean catchSurface(ServerLevel server) {
        Vec3 velocity = getDeltaMovement();
        if (velocity.y > .08 || velocity.lengthSqr() > 16) return false;
        StratagemCall call = StratagemRuntime.call(callInstanceId);
        if (!podCall(call) || call.landed() || call.beaconEntityId() != getId()
                || call.levelKey() != server.dimension()) return false;
        Vec3 start = position(), end = start.add(velocity);
        LivingEntity nearest = null;
        BeaconSurface.Anchor contact = null;
        AABB search = new AABB(start, end).inflate(6, 14, 6);
        for (LivingEntity actor : server.getEntitiesOfClass(LivingEntity.class, search,
                e -> e instanceof BeaconSurface && e.isAlive() && !e.isRemoved())) {
            var hit = ((BeaconSurface) actor).hd2$catchBeacon(start, end);
            if (hit == null || !(hit.fraction() >= 0 && hit.fraction() <= 1)) continue;
            if (contact == null || hit.fraction() < contact.fraction()) {
                nearest = actor;
                contact = hit;
            }
        }
        if (nearest == null) return false;
        Vec3 point = ((BeaconSurface) nearest).hd2$beaconPoint(contact);
        Vec3 along = start.lerp(end, contact.fraction());
        if (!safePoint(server, point) || point.distanceToSqr(along) > .16
                || blocked(server, start, along) || blocked(server, start, point)) return false;
        surfaceOwner = nearest.getUUID();
        surfaceAnchor = contact;
        land(point);
        if (!isRemoved()) HD2Weapons.logger().debug("[pod-beacon] attached call={} beacon={} actor={} point={}",
                callInstanceId, getId(), nearest.getId(), point);
        return true;
    }

    private boolean blocked(ServerLevel level, Vec3 from, Vec3 to) {
        // A diagonal transition can touch a third chunk at a corner. Never load it for a guide.
        if (!loadedSweep(level, from, to)) return true;
        return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, this)).getType() != HitResult.Type.MISS;
    }

    private static boolean loadedSweep(ServerLevel level, Vec3 from, Vec3 to) {
        if (!(from.distanceToSqr(to) <= 25)) return false;
        int x0 = (int)Math.floor(Math.min(from.x, to.x) - 1e-6) >> 4;
        int x1 = (int)Math.floor(Math.max(from.x, to.x) + 1e-6) >> 4;
        int z0 = (int)Math.floor(Math.min(from.z, to.z) - 1e-6) >> 4;
        int z1 = (int)Math.floor(Math.max(from.z, to.z) + 1e-6) >> 4;
        for (int x=x0; x<=x1; x++) for (int z=z0; z<=z1; z++)
            if (!level.getChunkSource().hasChunk(x,z)) return false;
        return true;
    }

    private static boolean safePoint(ServerLevel level, @Nullable Vec3 point) {
        if (point == null || !Double.isFinite(point.x + point.y + point.z)) return false;
        var pos = net.minecraft.core.BlockPos.containing(point);
        return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
                && level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private void followSurface(ServerLevel server) {
        if (surfaceOwner == null) return;
        Entity target = server.getEntity(surfaceOwner);
        Vec3 next = target instanceof BeaconSurface carrier && target.isAlive() && !target.isRemoved()
                ? carrier.hd2$beaconPoint(surfaceAnchor) : null;
        if (safePoint(server, next) && next.distanceToSqr(position()) <= 16
                && !blocked(server, position(), next)) {
            setPos(next);
            return;
        }
        // A lost host cannot spend the call again. Leave the marker at its last column.
        HD2Weapons.logger().debug("[pod-beacon] detached call={} point={}", callInstanceId, position());
        surfaceOwner = null;
        surfaceAnchor = null;
        detached = true;
    }

    private void settleLoose(ServerLevel server) {
        Vec3 next = position().add(0, -.6, 0);
        if (!safePoint(server, next) || !loadedSweep(server, position(), next)) { detached = false; return; }
        var floor = server.clip(new ClipContext(position(), next, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, this));
        setPos(floor.getLocation());
        if (floor.getType() != HitResult.Type.MISS) detached = false;
    }

    /** Validate the server call and in-world beacon together. Entity IDs can be reused. */
    @Nullable
    private static StratagemBeaconEntity current(ServerLevel level, StratagemCall call) {
        if (!podCall(call) || !call.landed() || call.levelKey() != level.dimension()
                || !(level.getEntity(call.beaconEntityId()) instanceof StratagemBeaconEntity b)
                || b.isRemoved() || !b.isLanded() || !call.callInstanceId().equals(b.callInstanceId)) return null;
        b.followSurface(level);
        return b;
    }

    public static Vec3 deliveryPoint(ServerLevel level, StratagemCall call) {
        var beacon = current(level, call);
        return beacon == null ? new Vec3(call.landingX(), call.landingY(), call.landingZ()) : beacon.position();
    }

    @Nullable
    public static UUID acquirePodGuide(ServerLevel level, UUID callId, UUID ownerId, int ticks) {
        var call = StratagemRuntime.call(callId);
        if (call == null || !call.ownerId().equals(ownerId)) return null;
        var beacon = current(level, call);
        if (beacon == null || beacon.surfaceOwner == null || beacon.guideUntil != 0) return null;
        beacon.guideUntil = Math.min(MAX_LANDED_TICKS, beacon.landedTicks + Math.clamp(ticks, 1, 180));
        HD2Weapons.logger().debug("[pod-beacon] guide call={} point={}", callId, beacon.position());
        return beacon.getUUID();
    }

    @Nullable
    public Vec3 podGuidePoint(UUID callId) {
        if (!(level() instanceof ServerLevel level) || isRemoved() || guideUntil <= landedTicks
                || callId == null || !callId.equals(callInstanceId)) return null;
        followSurface(level);
        return surfaceOwner == null ? null : position();
    }

    public void finishPodGuide(UUID callId) {
        if (!level().isClientSide() && guideUntil > 0 && callId != null && callId.equals(callInstanceId))
            discard();
    }

    private void tickLanded() {
        landedTicks++;
        if (level() instanceof ServerLevel server) {
            followSurface(server);
            if (detached) settleLoose(server);
        }
        emitTelegraph();
        // 信标自己不再触发载荷 —— 打击由炮弹命中触发（见 OrbitalShellEntity）。
        // 它只负责"留在这儿发提示"，等到打击生效之后再消失。
        if (landedTicks >= Math.max(impactAfterTicks + LINGER_TICKS, guideUntil)
                || guideUntil > 0 && landedTicks >= MAX_LANDED_TICKS) {
            this.discard();
        }
    }

    /**
     * 执行前的提示。
     * <p>
     * 要求"执行前提示"。第一版用粒子 + 一次音效，不用贴图 ——
     * 没有合法可分发的 HD2 素材，自制美术为后续补充。
     * <p>
     * 每 2 tick 一批，数量固定，因此一个信标的总粒子量是可算的（不是"每 tick 喷一堆"）。
     */
    private void emitTelegraph() {
        if (landedTicks % 2 != 0) {
            return;
        }
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        // 上升的白色光柱：读作"有东西正从天上下来"。
        level.sendParticles(ParticleTypes.END_ROD,
                this.getX(), this.getY() + 0.1D, this.getZ(),
                2, 0.15D, 0.05D, 0.15D, 0.02D);
        // 地面上的火点，标出落点本身。
        level.sendParticles(ParticleTypes.FLAME,
                this.getX(), this.getY() + 0.05D, this.getZ(),
                1, 0.1D, 0.0D, 0.1D, 0.0D);
    }

    // ------------------------------------------------------------------ 落地

    @Override
    protected boolean canHitEntity(Entity target) {
        // 专门的背部检测独立执行，避免提前撞上怪物的大碰撞箱。
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    /**
     * 可见距离放宽。
     * <p>
     * {@code ThrowableProjectile} 的默认实现按实体包围盒算，0.25 的球只有 64 格 ——
     * 而落地之后那根光柱有 120 格高，玩家在 100 格外就该能看见它指着天。
     */
    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        return distanceSqr < 512.0D * 512.0D;
    }

    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);
        if (this.level().isClientSide() || isLanded()) {
            return;
        }
        land(result.getLocation());
    }

    /**
     * 钉住落点。
     * <p>
     * 这是"服务端碰撞决定最终落点"的落地点：位置来自服务端的方块碰撞射线
     * （{@code ProjectileUtil.getHitResultOnMoveVector}），不是任何客户端上报值。
     */
    private void land(Vec3 impact) {
        this.setPos(impact.x, impact.y, impact.z);
        this.setDeltaMovement(Vec3.ZERO);
        // noGravity 是同步的，所以客户端也会停住下落。
        this.setNoGravity(true);
        this.entityData.set(DATA_LANDED, true);
        this.landedTicks = 0;

        if (this.level() instanceof ServerLevel level) {
            this.impactAfterTicks = StratagemService.onBeaconLanded(this);
            if (isRemoved()) {
                return;
            }
            // 同步出去，客户端才能画"预计着落 X.X 秒"。
            this.entityData.set(DATA_IMPACT_TICKS, Math.max(0, impactAfterTicks));
            level.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 1.2F, 1.6F);
        }
    }

    // ------------------------------------------------------------------ 持久化

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (callInstanceId != null) {
            tag.putUUID("Hd2StratagemCall", callInstanceId);
        }
        tag.putBoolean("Hd2BeaconLanded", isLanded());
        tag.putInt("Hd2BeaconLandedTicks", landedTicks);
        tag.putInt("Hd2BeaconImpactAfter", impactAfterTicks);
        tag.putString("Hd2BeaconStratagem", stratagemId());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("Hd2StratagemCall")) {
            callInstanceId = tag.getUUID("Hd2StratagemCall");
        }
        this.entityData.set(DATA_LANDED, tag.getBoolean("Hd2BeaconLanded"));
        this.landedTicks = tag.getInt("Hd2BeaconLandedTicks");
        this.impactAfterTicks = tag.getInt("Hd2BeaconImpactAfter");
        if (tag.contains("Hd2BeaconStratagem")) {
            this.entityData.set(DATA_STRATAGEM_ID, tag.getString("Hd2BeaconStratagem"));
        }
        this.entityData.set(DATA_IMPACT_TICKS, Math.max(0, impactAfterTicks));
    }
}
