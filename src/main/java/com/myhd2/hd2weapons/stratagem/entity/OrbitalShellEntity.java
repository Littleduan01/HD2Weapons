package com.myhd2.hd2weapons.stratagem.entity;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.StratagemBallistics;
import com.myhd2.hd2weapons.stratagem.StratagemCall;
import com.myhd2.hd2weapons.stratagem.StratagemPayloadDefinition;
import com.myhd2.hd2weapons.stratagem.StratagemRuntime;
import com.myhd2.hd2weapons.stratagem.StratagemService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 轨道炮弹 —— 真正从超级驱逐舰打下来的那一发。
 * <p>
 * <b>为什么是一个真实体，而不是"在信标位置直接炸"。</b> 早期设计是"信标落地 → 等
 * call-in → 原地爆炸"。那样看不出炮弹是从哪来的，也没法表达"半路撞上东西就炸"。
 * 现在改成：信标落地 → 从超级驱逐舰的炮口生成这一发 → 它自己飞下来 →
 * 撞到方块或生物就爆。**落点由服务端弹道决定，不是信标坐标。**
 * <p>
 * <b>飞行时间就是 call-in 时间。</b> 生成时按"距离 / callInTicks"算出速度，
 * 所以 HUD 上的 call-in 倒计时就是这个炮弹的剩余飞行时间 —— 两套计时不会各走各的。
 * <p>
 * <b>撞到活物也爆。</b> 每 tick 沿本 tick 的位移段做一次方块裁剪 + 一次生物扫描，
 * 取更近的那个作为爆点。所以一只 Warrior 挡在弹道上会被直接命中。
 * <p>
 * <b>没有客户端权威。</b> 位置由服务端积分，客户端那份只是被同步的副本；
 * 朝向通过 {@code setXRot/setYRot} 同步，渲染器不需要自己算速度方向。
 */
public class OrbitalShellEntity extends Entity {

    /** 兜底寿命：正常飞行远短于它。飞太久（比如被传送到虚空）就地炸掉，绝不留下永久实体。 */
    private static final int MAX_LIFETIME_TICKS = 20 * 30;
    private static final double SWEEP_PADDING = 1.5D;
    private static final int PREFETCH_TICKS = 8;
    private static final double MAX_PREFETCH_DISTANCE = 48.0D;
    private static final int MAX_TICKET_CHUNKS = 16;
    // Region distance 2 promotes FULL (33) to ENTITY_TICKING (31).
    private static final int TICKET_DISTANCE = 2;
    private static final TicketType<UUID> FLIGHT_TICKET = TicketType.create(
            "hd2_orbital_shell", Comparator.<UUID>naturalOrder(), MAX_LIFETIME_TICKS + 20);
    private static final TicketType<UUID> IMPACT_TICKET = TicketType.create(
            "hd2_orbital_impact", Comparator.<UUID>naturalOrder(), 3);

    /** 拖尾每 tick 的粒子量。固定值 —— 一个炮弹的总粒子量因此是可算的。 */
    private static final int TRAIL_SMOKE = 3;
    private static final int TRAIL_FLAME = 1;

    /** 属于哪一次呼叫。 */
    private UUID callInstanceId;
    /** 呼叫者，用于击杀归因。 */
    private UUID ownerId;
    /** 归因用的合成武器 id。 */
    private ResourceLocation creditGunId;

    /** 载荷参数：**在实体上存一份数值**，这样存档/读档后还能炸得对。 */
    private float directDamage;
    private float directRadius;
    private int directPenetration;
    private float explosionDamage;
    private float explosionRadius;
    private float explosionInnerRadius;
    private int explosionPenetration;

    /** 计划飞行 tick 数（HUD 倒计时用）。 */
    private int flightTicks;
    /** 目标点，用于兜底判定"飞过头了"。 */
    private Vec3 target = Vec3.ZERO;

    /** 单次爆炸守卫。 */
    private boolean detonated;

    /** Process-local ticket coordinates for the current and upcoming flight segments. */
    private FlightChunks ticketedChunks;
    private boolean waitedForChunks;

    // this-escape：构造器里调 setNoGravity。这个方法在 Entity 上不是 final，
    // 严格讲子类重写它时会在子类初始化完成前被调用。这两个类都不打算被继承，
    // 而且真正需要 noGravity 的时机是 addFreshEntity 之后 —— 见调用点。
    // 加抑制而不是把 setNoGravity 挪出去：Entity 的 noGravity 只有 setter，
    // 没有别的写法。项目规范要求"零新警告"，所以显式标注。
    @SuppressWarnings("this-escape")
    public OrbitalShellEntity(EntityType<? extends OrbitalShellEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    // ------------------------------------------------------------------ 发射

    /**
     * 从 {@code from} 打向 {@code target}，在 {@code flightTicks} 内到达 —— **走抛物线**。
     * <p>
     * 初速是解出来的，不是拍脑袋给的：
     * <pre>
     *   x(t) = x0 + vx·t                    水平匀速
     *   y(t) = y0 + vy0·t − ½·g·t²          竖直受重力
     *   令 y(T) = y1  →  vy0 = (y1 − y0 + ½·g·T²) / T
     * </pre>
     * 于是"落点准"和"看起来像打下来的一炮"同时成立 —— 不需要额外的时间补偿。
     */
    public static OrbitalShellEntity launch(ServerLevel level, Vec3 from, Vec3 target,
                                            int flightTicks, StratagemCall call) {
        OrbitalShellEntity shell = new OrbitalShellEntity(
                com.myhd2.hd2weapons.registry.HD2WeaponEntities.ORBITAL_SHELL.get(), level);
        shell.callInstanceId = call.callInstanceId();
        shell.ownerId = call.ownerId();
        StratagemPayloadDefinition payload = call.payload();
        shell.directDamage = payload.directDamage();
        shell.directRadius = payload.effectiveDirectRadius();
        shell.directPenetration = payload.directPenetration();
        shell.explosionDamage = payload.explosionDamage();
        shell.explosionRadius = payload.explosionRadius();
        shell.explosionInnerRadius = payload.effectiveInnerRadius();
        shell.explosionPenetration = payload.explosionPenetration();
        shell.creditGunId = call.playerOwned() ? payload.creditGunId() : null;
        shell.target = target;
        int ticks = Math.max(1, flightTicks);
        shell.flightTicks = ticks;

        shell.setPos(from.x, from.y, from.z);
        Vec3 delta = StratagemBallistics.muzzleVelocity(from, target, ticks);
        shell.setDeltaMovement(delta);
        shell.applyRotationFrom(delta);
        if (shell.reserveFlightChunks(level, from, from.add(delta), delta) == null) {
            shell.discard();
            return shell;
        }
        boolean added = false;
        try {
            added = level.addFreshEntity(shell);
        } finally {
            if (!added) shell.updateFlightTickets(level, null);
        }
        if (!added) {
            HD2Weapons.logger().warn("[HD2Weapons] orbital shell spawn refused for call {}",
                    call.callInstanceId());
            return shell;
        }
        com.myhd2.hd2weapons.registry.HD2WeaponSounds.shell(level,target,false);
        HD2Weapons.logger().info(
                "[HD2Weapons] orbital shell launched: call={} from ({}, {}, {}) to ({}, {}, {}) "
                        + "in {} tick(s), muzzle v=({}, {}, {})",
                call.callInstanceId(),
                fmt(from.x), fmt(from.y), fmt(from.z),
                fmt(target.x), fmt(target.y), fmt(target.z),
                ticks, String.format("%.3f", delta.x), String.format("%.3f", delta.y),
                String.format("%.3f", delta.z));
        return shell;
    }

    private static String fmt(double v) {
        return String.format("%.1f", v);
    }

    private void applyRotationFrom(Vec3 delta) {
        double horizontal = delta.horizontalDistance();
        this.setYRot((float) (net.minecraft.util.Mth.atan2(delta.x, delta.z) * 180.0F / Math.PI));
        this.setXRot((float) (net.minecraft.util.Mth.atan2(delta.y, horizontal) * 180.0F
                / Math.PI));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    // ------------------------------------------------------------------ tick

    @Override
    public void tick() {
        super.tick();
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        if (detonated || StratagemRuntime.call(callInstanceId) == null) {
            this.discard();
            return;
        }

        Vec3 from = this.position();
        // 先加重力再位移 —— 这一步是抛物线本身。少了它，弹道就是一条直线。
        Vec3 delta = this.getDeltaMovement().add(0.0D, -StratagemBallistics.GRAVITY, 0.0D);
        Vec3 to = from.add(delta);
        FlightChunks sweep = reserveFlightChunks(level, from, to, delta);
        if (sweep == null) {
            discard();
            return;
        }
        boolean ready = sweep.ready(level, blockPosition().getY());
        waitedForChunks |= !ready;
        if (waitedForChunks && tickCount > MAX_LIFETIME_TICKS) {
            HD2Weapons.logger().warn("[HD2Weapons] orbital shell {} timed out after waiting for chunks",
                    callInstanceId);
            discard();
            return;
        }
        // Chunk tickets are asynchronous. Keep the same position and velocity until the
        // entire next segment is ready for collision and entity ticking.
        if (!ready) return;
        this.setDeltaMovement(delta);

        // 沿本 tick 的位移段找最近的命中：方块裁剪 vs 生物扫描，取更近的那个。
        Vec3 impact = null;
        BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        if (blockHit.getType() != HitResult.Type.MISS) {
            impact = blockHit.getLocation();
        }
        double bestDistance = impact == null ? Double.MAX_VALUE : from.distanceTo(impact);

        Entity hitEntity = findEntityOnPath(from, to);
        if (hitEntity != null) {
            double entityDistance = from.distanceTo(closestPointOn(hitEntity, from, to));
            if (entityDistance < bestDistance) {
                impact = closestPointOn(hitEntity, from, to);
            }
        }

        if (impact != null) {
            detonate(impact);
            return;
        }

        this.setPos(to.x, to.y, to.z);
        applyRotationFrom(delta);
        emitTrail(from);

        // 兜底：飞过目标下方太多 / 活太久 —— 就地引爆，绝不留下一个永远在飞的实体。
        boolean overshot = this.getY() < target.y - 6.0D;
        if (overshot || this.tickCount > MAX_LIFETIME_TICKS) {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] orbital shell {} detonating in place (overshot={}, age={})",
                    callInstanceId, overshot, this.tickCount);
            detonate(this.position());
        }
    }

    /**
     * 弹道上的第一个活物。
     * <p>
     * 用膨胀后的包围盒先粗筛，再对每个候选算"线段到它包围盒的最近点" ——
     * 这样高速飞行时不会因为"这一 tick 直接跨过了整只虫"而漏判。
     */
    private Entity findEntityOnPath(Vec3 from, Vec3 to) {
        AABB sweep = new AABB(from, to).inflate(SWEEP_PADDING);
        List<Entity> candidates = this.level().getEntities(this, sweep,
                e -> e instanceof LivingEntity && e.isAlive() && e != this);
        Entity best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity candidate : candidates) {
            Vec3 point = closestPointOn(candidate, from, to);
            double distance = from.distanceTo(point);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private static Vec3 closestPointOn(Entity entity, Vec3 from, Vec3 to) {
        // AABB.clip 给的是"线段进入包围盒的入射点"，正是我们想要的爆点。
        return entity.getBoundingBox().inflate(0.3D).clip(from, to).orElse(to);
    }

    private FlightChunks reserveFlightChunks(ServerLevel level, Vec3 from, Vec3 to, Vec3 delta) {
        FlightChunks sweep = FlightChunks.of(from, to);
        if (sweep.size() > MAX_TICKET_CHUNKS) {
            HD2Weapons.logger().warn("[HD2Weapons] orbital shell {} exceeds its per-step chunk budget",
                    callInstanceId);
            return null;
        }
        double ahead = Math.min(PREFETCH_TICKS, MAX_PREFETCH_DISTANCE / delta.horizontalDistance());
        FlightChunks upcoming = FlightChunks.of(from, to.add(delta.x * ahead, 0.0D, delta.z * ahead));
        updateFlightTickets(level, upcoming.size() <= MAX_TICKET_CHUNKS ? upcoming : sweep);
        return sweep;
    }

    private void updateFlightTickets(ServerLevel level, FlightChunks next) {
        FlightChunks previous = ticketedChunks;
        if (Objects.equals(previous, next)) return;
        // Add the next section before releasing the old one so our current chunk stays active.
        if (next != null) {
            for (int x = next.minX(); x <= next.maxX(); x++) {
                for (int z = next.minZ(); z <= next.maxZ(); z++) {
                    if (previous == null || !previous.contains(x, z)) {
                        level.getChunkSource().addRegionTicket(FLIGHT_TICKET, new ChunkPos(x, z),
                                TICKET_DISTANCE, getUUID());
                    }
                }
            }
        }
        if (previous != null) {
            for (int x = previous.minX(); x <= previous.maxX(); x++) {
                for (int z = previous.minZ(); z <= previous.maxZ(); z++) {
                    if (next == null || !next.contains(x, z)) {
                        level.getChunkSource().removeRegionTicket(FLIGHT_TICKET, new ChunkPos(x, z),
                                TICKET_DISTANCE, getUUID());
                    }
                }
            }
        }
        ticketedChunks = next;
    }

    private record FlightChunks(int minX, int minZ, int maxX, int maxZ) {
        private static FlightChunks of(Vec3 from, Vec3 to) {
            return new FlightChunks(
                    SectionPos.blockToSectionCoord(Math.min(from.x, to.x) - SWEEP_PADDING),
                    SectionPos.blockToSectionCoord(Math.min(from.z, to.z) - SWEEP_PADDING),
                    SectionPos.blockToSectionCoord(Math.max(from.x, to.x) + SWEEP_PADDING),
                    SectionPos.blockToSectionCoord(Math.max(from.z, to.z) + SWEEP_PADDING));
        }

        private long size() {
            return (maxX - minX + 1L) * (maxZ - minZ + 1L);
        }

        private boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        private boolean ready(ServerLevel level, int y) {
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (level.getChunkSource().getChunkNow(x, z) == null
                            || !level.areEntitiesLoaded(ChunkPos.asLong(x, z))
                            || !level.isPositionEntityTicking(pos.set(x << 4, y, z << 4))) return false;
                }
            }
            return true;
        }
    }

    @Override
    public void remove(RemovalReason reason) {
        if (level() instanceof ServerLevel level) updateFlightTickets(level, null);
        super.remove(reason);
    }

    @Override
    public void onRemovedFromLevel() {
        // Chunk unload may use final Entity.setRemoved instead of remove.
        if (level() instanceof ServerLevel level) updateFlightTickets(level, null);
        super.onRemovedFromLevel();
    }

    /** 拖尾：一小股烟 + 一点火。数量固定，不是每 tick 喷一堆。 */
    private void emitTrail(Vec3 at) {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        level.sendParticles(ParticleTypes.LARGE_SMOKE, at.x, at.y, at.z,
                TRAIL_SMOKE, 0.12D, 0.12D, 0.12D, 0.01D);
        level.sendParticles(ParticleTypes.FLAME, at.x, at.y, at.z,
                TRAIL_FLAME, 0.06D, 0.06D, 0.06D, 0.0D);
    }

    /** 命中：交给服务端结算载荷，然后自毁。 */
    private void detonate(Vec3 at) {
        if (detonated) {
            return;
        }
        detonated = true;
        this.setPos(at.x, at.y, at.z);
        if (this.level() instanceof ServerLevel level) {
            // BlastEntity applies damage on its own tick. Keep a remote impact chunk ticking
            // briefly after this shell releases its flight tickets.
            level.getChunkSource().addRegionTicket(IMPACT_TICKET, chunkPosition(), TICKET_DISTANCE, getUUID());
            StratagemService.onShellImpact(this, level, at);
        }
        this.discard();
    }

    // ------------------------------------------------------------------ 访问器

    public UUID callInstanceId() {
        return callInstanceId;
    }

    public UUID ownerId() {
        return ownerId;
    }

    public ResourceLocation creditGunId() {
        return creditGunId;
    }

    public float directDamage() {
        return directDamage;
    }

    public float directRadius() {
        return directRadius;
    }

    public int directPenetration() {
        return directPenetration;
    }

    public float explosionDamage() {
        return explosionDamage;
    }

    public float explosionRadius() {
        return explosionRadius;
    }

    public float explosionInnerRadius() {
        return explosionInnerRadius;
    }

    public int explosionPenetration() {
        return explosionPenetration;
    }

    public int flightTicks() {
        return flightTicks;
    }

    /** 剩余飞行 tick（HUD 用；服务端算，客户端只显示）。 */
    public int remainingFlightTicks() {
        return Math.max(0, flightTicks - this.tickCount);
    }

    // ------------------------------------------------------------------ 实体样板

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // 位置与朝向走原版同步，没有额外字段要同步。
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
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        // 从 120 格高空打下来，默认的可见距离会把它裁掉。
        return distanceSqr < 512.0D * 512.0D;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.hasUUID("Hd2ShellCall")) {
            callInstanceId = tag.getUUID("Hd2ShellCall");
        }
        if (tag.hasUUID("Hd2ShellOwner")) {
            ownerId = tag.getUUID("Hd2ShellOwner");
        }
        if (tag.contains("Hd2ShellCredit")) {
            creditGunId = ResourceLocation.tryParse(tag.getString("Hd2ShellCredit"));
        }
        directDamage = tag.getFloat("Hd2ShellDirect");
        directRadius = tag.getFloat("Hd2ShellDirectRadius");
        directPenetration = tag.getInt("Hd2ShellDirectPen");
        explosionDamage = tag.getFloat("Hd2ShellBlast");
        explosionRadius = tag.getFloat("Hd2ShellBlastRadius");
        explosionInnerRadius = tag.getFloat("Hd2ShellBlastInner");
        explosionPenetration = tag.getInt("Hd2ShellBlastPen");
        flightTicks = tag.getInt("Hd2ShellFlight");
        detonated = tag.getBoolean("Hd2ShellDone");
        target = new Vec3(tag.getDouble("Hd2ShellTargetX"), tag.getDouble("Hd2ShellTargetY"),
                tag.getDouble("Hd2ShellTargetZ"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        if (callInstanceId != null) {
            tag.putUUID("Hd2ShellCall", callInstanceId);
        }
        if (ownerId != null) {
            tag.putUUID("Hd2ShellOwner", ownerId);
        }
        if (creditGunId != null) {
            tag.putString("Hd2ShellCredit", creditGunId.toString());
        }
        tag.putFloat("Hd2ShellDirect", directDamage);
        tag.putFloat("Hd2ShellDirectRadius", directRadius);
        tag.putInt("Hd2ShellDirectPen", directPenetration);
        tag.putFloat("Hd2ShellBlast", explosionDamage);
        tag.putFloat("Hd2ShellBlastRadius", explosionRadius);
        tag.putFloat("Hd2ShellBlastInner", explosionInnerRadius);
        tag.putInt("Hd2ShellBlastPen", explosionPenetration);
        tag.putInt("Hd2ShellFlight", flightTicks);
        tag.putBoolean("Hd2ShellDone", detonated);
        tag.putDouble("Hd2ShellTargetX", target.x);
        tag.putDouble("Hd2ShellTargetY", target.y);
        tag.putDouble("Hd2ShellTargetZ", target.z);
    }
}
