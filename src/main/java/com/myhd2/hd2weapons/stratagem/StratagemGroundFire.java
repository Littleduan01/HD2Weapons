package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.combat.GroundFireDamageEvent;
import com.myhd2.hd2weapons.combat.KillCredit;
import com.myhd2.hd2weapons.registry.HD2WeaponParticles;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 打击落点的**地面火场**（凝固汽油弹）。
 * <p>
 * 实测反馈：「轨道火应该在地上留下火焰的」—— 只点燃一次活物 + 喷一发粒子，
 * 地上看起来还是干干净净的。
 * <p>
 * <b>为什么不是放 {@code Blocks.FIRE}。</b> 那是"真的把世界点着"：火会蔓延，
 * 森林会烧光，而且**不可逆**。凝固汽油弹落在玩家基地旁边一次，代价就是一片焦土 ——
 * 这不是"打击效果"，这是 griefing。真正的地形改动已经另有开关
 * （payload 的 {@code terrainRadius}），两者不该混在一起。
 * <p>
 * 所以这里做的是**一片有时限的火场**：
 * <ul>
 *   <li>每 {@link #PARTICLE_INTERVAL} tick 在范围内撒一层火焰 / 岩浆 / 浓烟粒子
 *       —— 看上去就是地上在烧；</li>
 *   <li>每 {@link #IGNITE_INTERVAL} tick 把范围内的活物**重新点燃**
 *       —— 所以站进去会持续着火，来就好了；</li>
 *   <li>到点自己消失，**一个方块都不改**。</li>
 * </ul>
 * <p>
 * <b>它不碰世界，所以没有清理负担。</b> 和 {@link StratagemFlash}（那个真的放光源方块、
 * 所以要记着撤）是两种东西 —— 这里连"撤"都不需要，只是停止喷。
 * <p>
 * <b>上限。</b> 弹幕 25 发连着落，不留上限就是 25 片重叠的火。
 * 超过 {@link #MAX_PATCHES} 时**顶掉最早的一片** —— 弹幕是往前推进的，新火比旧火重要。
 * <p>
 * <b>不做每 tick 全玩家扫描<只遍历**当前活跃的火场**，
 * 数量被 {@link #MAX_PATCHES} 界住。
 * <p>
 * <b>粒子量的账（调参数之前先看这里）。</b> 以凝固汽油弹为例：
 * <pre>
 *   25 发落在约 25 秒，每片火活 4 秒
 *   → 同时存活 ≈ 25/25 × 4 ≈ 4~5 片
 *   → 每片每次 16 FLAME + 1 LAVA + 4 SMOKE = 21 个，每 4 tick 一次
 *   → 常态 ≈ 4.5 × 21 / 4 ≈ 24 粒子/tick；最坏（8 片）≈ 42/tick
 *   → 粒子寿命 1~2 秒 → 同屏约 400~800 个
 * </pre>
 * 作为对照：**一片着火的森林**（几十个火方块各喷 2~4 个/tick）是 100~200/tick 量级。
 * 所以这里比"烧森林"低一个档，落在"一棵营火 ~1/tick"和它之间。
 * <p>
 * <b>开销在客户端渲染，不在服务端。</b> {@code sendParticles} 每个粒子类型只发
 * **一个包**（count 写在包里，偏移由客户端随机生成），所以网络是
 * 每片每次 3 个包 ≈ 3~4 包/tick（约几百字节），可以忽略。
 * 服务端每 10 tick 才做一次范围实体查询，且只查活跃火场。
 */
public final class StratagemGroundFire {

    /**
     * 同时最多几片火场。
     * <p>
     * 正常情况远用不到：25 发落在约 25 秒里、每片活 4 秒 → 同时大约 4~5 片。
     * 这个上限是防"有人把 igniteSeconds 调到 30"那类配置。
     * <p>
     * <b>它同时是粒子量的上界</b>：{@code MAX_PATCHES × MAX_PARTICLES / PARTICLE_INTERVAL}
     * = 8 × 21 / 4 ≈ 42 粒子/tick（最坏情况）。见类注释里的账。
     */
    private static final int MAX_PATCHES = 8;

    /** 每片火多久喷一次粒子（tick）。3 太密（25 发叠起来会糊），5 又显得断续。 */
    private static final int PARTICLE_INTERVAL = 4;
    /** 每片火多久给范围内的活物续一次火（tick）。 */
    private static final int IGNITE_INTERVAL = 10;
    /**
     * 单次 FLAME 数量上限。
     * <p>
     * <b>为什么是 16 而不是 32。</几片火是**互相重叠**的 —— 4~5 片盖在
     * 同一片 25m 区域上，每片再喷 32 个就是 40 粒子/tick、同屏上千个，
     * 而且**看起来并不会更旺**（重叠区域已经饱和了）。16 是"够密"和"不糊"的分界。
     * <p>
     * 想调大之前先看类注释里的算式 —— 那是"这一改会变成多少粒子/tick"的答案。
     */
    private static final int MAX_PARTICLES = 16;
    /** 火场半径上限（格）。防配置写大。 */
    private static final float MAX_FIRE_RADIUS = 12.0F;

    /** 多久结算一次火伤害（tick）。1 秒 —— HD2 的状态伤害就是按秒走的。 */
    private static final int FIRE_DAMAGE_INTERVAL = 20;
    /**
     * 火伤害那一发的**结算半径**（格）。
     * <p>
     * ⚠️ <b>不能太小。</b> 它走的是爆炸的"逐部位"路径，
     * 而 {@code AreaDamageHandler.applyBlastToEveryPartReached} 在
     * {@code resolveAllInRadius} 返回空时会 {@code event.setAmount(0)} ——
     * 也就是**把伤害清零却什么都不结算**。半径小到够不着任何部位时，
     * 火就是"看得见、不掉血"，而且不报任何错。2.0 格能稳定够到脚/腿。
     * <p>
     * 它同时也是"一秒钟能烧到几个部位"的上界：命中数 = 这个球里的部位数。
     */
    private static final float FIRE_BLAST_RADIUS = 2.0F;

    /** 活跃的火场。 */
    private static final List<Patch> PATCHES = new ArrayList<>();

    /**
     * 一片火场。
     * <p>
     * 只有 {@code endTick} 一个时间字段 —— 粒子 / 续火的节奏用
     * {@code now % INTERVAL == 0} 现算，不用每片记两个"下次该什么时候"。
     * 这样 record 可以是不可变的，也不需要为了推进状态重建它。
     */
    /** 每片火场最多放置多少个真实火焰方块，过期自动熄灭，避免永久烧毁地形（D17: 28→14，总上限 112）。 */
    private static final int MAX_FIRE_BLOCKS_PER_PATCH = 14;

    private record Patch(ResourceKey<Level> dimension, Vec3 center, float radius, long endTick,
                         float damage, int penetration, UUID ownerId, KillCredit credit,
                         List<BlockPos> fireBlocks) {
    }

    /** 这一 tick 要结算的一个目标，以及**覆盖它的那片火**（重叠时取伤害高的那片）。 */
    private record Hit(LivingEntity target, Patch patch) {
    }

    private StratagemGroundFire() {
    }

    /**
     * 点起一片火。
     *
     * @param durationTicks 烧多久（tick）
     */
    public static void light(ServerLevel level, Vec3 center, float radius, int durationTicks,
                             float damage, int penetration, UUID ownerId, KillCredit credit) {
        if (durationTicks <= 0 || radius <= 0.0F) {
            return;
        }
        if (PATCHES.size() >= MAX_PATCHES) {
            // 顶掉最早的 —— 弹幕往前推进，旧火已经烧过了；同时熄灭它放下的真实火焰方块。
            Patch oldest = PATCHES.remove(0);
            ServerLevel oldLevel = level.getServer().getLevel(oldest.dimension());
            if (oldLevel != null) extinguish(oldLevel, oldest);
        }
        float clampedRadius = Math.min(radius, MAX_FIRE_RADIUS);
        List<BlockPos> placed = placeRealFire(level, center, clampedRadius);
        PATCHES.add(new Patch(level.dimension(), center,
                clampedRadius, level.getGameTime() + durationTicks,
                Math.max(0.0F, damage), penetration, ownerId,
                credit == null ? KillCredit.NONE : credit, placed));
    }

    /** 在落点半径内的地表空气格放置真实 {@code Blocks.FIRE}，并记录坐标以便到期清理。 */
    private static List<BlockPos> placeRealFire(ServerLevel level, Vec3 center, float radius) {
        List<BlockPos> placed = new ArrayList<>();
        BlockState fire = Blocks.FIRE.defaultBlockState();
        int baseX = (int) Math.floor(center.x);
        int baseY = (int) Math.floor(center.y);
        int baseZ = (int) Math.floor(center.z);
        int r = Math.max(1, (int) Math.ceil(radius));
        double rSqr = radius * radius;
        for (int attempt = 0; attempt < MAX_FIRE_BLOCKS_PER_PATCH * 3 && placed.size() < MAX_FIRE_BLOCKS_PER_PATCH; attempt++) {
            double ang = level.random.nextDouble() * Math.PI * 2.0D;
            double dist = Math.sqrt(level.random.nextDouble()) * radius;
            int x = baseX + (int) Math.round(Math.cos(ang) * dist);
            int z = baseZ + (int) Math.round(Math.sin(ang) * dist);
            if ((x - baseX) * (x - baseX) + (z - baseZ) * (z - baseZ) > rSqr + r) continue;
            for (int dy = 3; dy >= -4; dy--) {
                BlockPos pos = new BlockPos(x, baseY + dy, z);
                if (!level.hasChunkAt(pos)) break;
                BlockState state = level.getBlockState(pos);
                if (state.is(Blocks.FIRE)) break;
                if (state.isAir() && fire.canSurvive(level, pos)) {
                    level.setBlock(pos, fire, 3);
                    placed.add(pos);
                    break;
                }
            }
        }
        return placed;
    }

    private static void extinguish(ServerLevel level, Patch patch) {
        for (BlockPos pos : patch.fireBlocks()) {
            if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.FIRE)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            }
        }
    }

    /** 每服务端 tick 调一次：到点的熄灭，其余喷粒子 / 续火 / 结算伤害。 */
    public static void tick(MinecraftServer server) {
        if (PATCHES.isEmpty()) {
            return;
        }
        // 节奏用主世界时间算（各维度是同步 tick 的），过期判定用各自维度的时间。
        long now = server.overworld().getGameTime();
        boolean particleTick = now % PARTICLE_INTERVAL == 0L;
        boolean igniteTick = now % IGNITE_INTERVAL == 0L;
        boolean damageTick = now % FIRE_DAMAGE_INTERVAL == 0L;
        // 这一 tick 已经收集到的目标。**按实体去重** —— 站在两三片火重叠的地方
        // 不该吃两三倍伤害。
        Map<Integer, Hit> hits = damageTick ? new LinkedHashMap<>() : null;

        Iterator<Patch> it = PATCHES.iterator();
        while (it.hasNext()) {
            Patch patch = it.next();
            ServerLevel level = server.getLevel(patch.dimension());
            if (level == null || level.getGameTime() >= patch.endTick()) {
                if (level != null) extinguish(level, patch);
                it.remove();
                continue;
            }
            if (particleTick) {
                emitFlames(level, patch);
            }
            if (igniteTick) {
                reIgnite(level, patch);
            }
            if (hits != null) {
                collectTargets(level, patch, hits);
            }
        }
        if (hits != null && !hits.isEmpty()) {
            applyFireDamage(hits);
        }
    }

    /** 把这片火覆盖到的活物收进 {@code out}；同一只被多片火覆盖时保留**伤害高的那片**。 */
    private static void collectTargets(ServerLevel level, Patch patch, Map<Integer, Hit> out) {
        if (patch.damage() <= 0.0F) {
            return;
        }
        double r = Math.max(1.0D, patch.radius());
        Vec3 c = patch.center();
        AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (!target.isAlive()) {
                continue;
            }
            out.merge(target.getId(), new Hit(target, patch),
                    (a, b) -> b.patch().damage() > a.patch().damage() ? b : a);
        }
    }

    /**
     * 结算一次火伤害 —— **每个目标一发**，走 {@code BlastEntity}。
     * <p>
     * <b>为必须是 {@code BlastEntity}。</b> HD2 的护甲/穿甲/逐部位结算只在
     * {@code AreaDamageHandler} 里，而它只认两种来源：带 {@code IS_EXPLOSION} 标签的，
     * 和 {@code ShrapnelEntity}。其它伤害直接放行走原版逻辑。
     * 而 HD2Weapons **不能**反向依赖 HD2Enemies（会成环），所以唯一的通道就是
     * {@code BlastEntity} —— 它也正是那条管线设计上认的载体。
     * 于是火伤害**天然带穿甲**（{@code firePenetration}），会被部位的 AV 减免，
     * 而不是无脑穿透。
     * <p>
     * <b>爆心取目标自身位置</b>，三个好处：
     * <ol>
     *   <li>{@code BlastEntity.applyKnockback} 对"零位移"直接 return —— 火焰不会把人推飞；</li>
     *   <li>伤害衰减按"到目标包围盒的距离"算，爆心就在身上 → 全额；</li>
     *   <li>命中部位由管线按"离爆心最近"解析，所以烧到的是挨着的那几个部位。</li>
     * </ol>
     * <p>
     * <b>静默</b>（{@code armCreditedSilent}）：火有自己的粒子，不需要每秒再炸一次视觉。
     * <p>
     * <b>内半径 = 外半径</b> → 球内一律全额，没有"中心热边缘凉"的衰减 ——
     * 一片火里的温度应该是均匀的。
     */
    private static void applyFireDamage(Map<Integer, Hit> hits) {
        for (Hit hit : hits.values()) {
            LivingEntity target = hit.target();
            if (!(target.level() instanceof ServerLevel level) || !target.isAlive()) {
                continue;
            }
            Patch patch = hit.patch();
            Entity owner = patch.ownerId() == null ? null : level.getEntity(patch.ownerId());
            // Route through decoupled GroundFireDamageEvent so HD2Enemies
            // settles per-part AV damage via TerminidDamagePipeline without spawning a BlastEntity
            // per target per second. Non-Terminid living targets take standard fire damage.
            GroundFireDamageEvent event = new GroundFireDamageEvent(
                    level, target, target.position(), patch.damage(), FIRE_BLAST_RADIUS,
                    patch.penetration(), owner, patch.credit());
            NeoForge.EVENT_BUS.post(event);
            if (!event.isHandled()) {
                target.invulnerableTime = 0;
                DamageSource src = owner != null
                        ? level.damageSources().explosion(null, owner)
                        : level.damageSources().onFire();
                target.hurt(src, patch.damage());
            }
        }
    }

    /**
     * 撒一层火焰 / 岩浆 / 浓烟。
     * <p>
     * 数量按半径**平方**给（面积随半径平方增长），再夹到 {@link #MAX_PARTICLES} ——
     * 不夹的话半径 10 的火场一次就是 80 个粒子，25 发叠起来能把客户端糊住。
     */
    private static void emitFlames(ServerLevel level, Patch patch) {
        Vec3 c = patch.center();
        double r = patch.radius();
        // Ground fire blocks were halved (D17: 28->14/patch); boost flame particles slightly to compensate visually.
        level.sendParticles(ParticleTypes.FLAME, c.x, c.y + 0.35D, c.z,
                Math.min(10, (int) (r * 0.9D) + 4), r * 0.65D, 0.25D, r * 0.65D, 0.01D);
        level.sendParticles(ParticleTypes.LARGE_SMOKE, c.x, c.y + 1.0D, c.z,
                Math.min(4, (int) (r * 0.25D) + 1), r * 0.6D, 0.5D, r * 0.6D, 0.01D);
    }

    /**
     * 把火场里的活物**重新点燃**。
     * <p>
     * <b>为什么要反复点而不是一次点够。</b> 一次点燃 4 秒的话，第 5 秒走进来就没事了 ——
     * 而 HD2 的凝固汽油弹是"这片地**在烧**"，站进去就该着火。所以按
     * {@link #IGNITE_INTERVAL} 续，走出范围自然就不再续，火也就灭了。
     */
    private static void reIgnite(ServerLevel level, Patch patch) {
        double r = Math.max(1.0D, patch.radius());
        Vec3 c = patch.center();
        AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (target.isAlive()) {
                // 续到"下一次续火之后"，这样两次续火之间不会断。
                target.igniteForSeconds(IGNITE_INTERVAL / 20.0F + 1.0F);
            }
        }
    }

    /** 服务端停止 / 世界卸载：熄灭已放置的真实火焰并清空火场表。 */
    public static void clearAll(MinecraftServer server, String why) {
        if (PATCHES.isEmpty()) {
            return;
        }
        int count = PATCHES.size();
        if (server != null) {
            for (Patch patch : PATCHES) {
                ServerLevel level = server.getLevel(patch.dimension());
                if (level != null) extinguish(level, patch);
            }
        }
        PATCHES.clear();
        HD2Weapons.logger().info("[HD2Weapons] {} ground fire patch(es) extinguished & dropped - {}",
                count, why);
    }

    public static void clearAll(String why) {
        clearAll(null, why);
    }

    /** 当前活跃火场数（诊断用）。 */
    public static int activePatches() {
        return PATCHES.size();
    }
}
