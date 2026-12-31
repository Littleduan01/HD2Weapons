package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * A one-tick carrier for an HD2 explosion.
 * <p>
 * <b>Why this exists instead of {@code Level#explode}.</b> Vanilla explosion damage is a
 * function of the explosion's radius, not a value you can set: a radius-2.5 blast does
 * about 2.5 damage at the centre. HD2 numbers are absolute (the AC-8's burst is 150, the
 * CB-9's is 350), so they cannot be expressed as a vanilla radius without absurd sizes.
 * Applying the damage directly also means the numbers stay tunable from the weapon JSON.
 * <p>
 * <b>Why an entity at all.</b> The Terminid damage pipeline picks the body part from
 * {@code DamageSource#getSourcePosition()} - the blast centre. A damage source built from
 * {@code null} has no position, and the pipeline then falls back to the victim's own
 * origin, which resolves to whichever leg happens to sit closest. That is precisely the
 * "I shot the left leg and the right one came off" class of bug this project already
 * spent a ticket on, so the blast needs a real position. This entity supplies it.
 * <p>
 * Living one tick is deliberate: {@code detonate()} runs on the entity's first tick,
 * which is after the impact that armed it has finished resolving, so the blast can never
 * re-enter TaCZ's hit handling for the entity that is mid-damage.
 * <p>
 * Never sent to clients ({@code clientTrackingRange 0}); the particles and sound are
 * broadcast explicitly instead.
 */
public class BlastEntity extends Entity implements KillCreditSource {

    /** Blast damage at the centre, before distance falloff. */
    private float damage;

    /** Blast radius in blocks. */
    private float radius;

    /**
     * Full-damage radius in blocks, or {@code <= 0} for "not specified".
     * <p>
     * <b>HD2 ships this as a per-weapon number, independent of {@link #radius}.</b> Across the
     * 14 weapons in {@code tools/hd2_data/explosions.json} the ratio runs from 0.167
     * ({@code zeta:ultimatum}, 2.0 / 12.0) to 0.767 ({@code zeta:plas45}, 2.3 / 3.0), and only
     * 5 of the 14 are 0.5. Deriving it as {@code radius * 0.5} - which is what this class used
     * to do - made the Ultimatum's full-damage zone <b>3x too large</b>.
     * <p>
     * Stored as a field rather than recomputed so {@link #innerRadius()} and the falloff in
     * {@link #detonate()} cannot drift apart; the class already carries a comment promising
     * they fall at the same distance.
     */
    private float innerRadius = -1.0F;

    /**
     * Armour penetration of this blast at the centre.
     * <p>
     * Carried on the blast rather than read from a constant at the damage site, because HD2's
     * explosion rule is a function of DISTANCE: full AP inside the inner radius, one less in
     * the outer ring (never below 2). A single constant cannot express that.
     */
    private int penetration = DEFAULT_PENETRATION;

    /**
     * Default blast penetration when the caller does not name one.
     * <p>
     * 4 = heavy armour. Exceeds a Warrior's AV2 body so explosives reliably hurt Terminids,
     * but stays below the top tiers so dedicated anti-tank weapons remain the answer to the
     * heaviest targets.
     */
    public static final int DEFAULT_PENETRATION = 4;

    /** Armour penetration at the centre of this blast. */
    public int penetration() {
        return penetration;
    }

    /**
     * 拆毁值（HD2 的 <b>Demolition Force</b>），爆炸中心处的值。
     * <p>
     * <b>与伤害、穿甲都无关的一个独立数值。</b> HD2 wiki 两处原文：拆毁判定
     * "Armor penetration is <b>irrelevant</b> to this check, as is <b>damage</b>"。
     * 所以它既不能从 {@link #penetration} 推、也不能从 {@link #damage} 推 ——
     * 一颗 AP6 的 2500 伤害炮弹（EAT-411）是 40，一颗 AP3 的 400 伤害榴弹（GL-21）是 30，
     * 而 20 的 R-36/CB-9 也照样是爆炸武器。唯一来源是每把武器自己的表
     * （见 {@code ADR-008} §2.2.1 与 {@link com.myhd2.hd2weapons.data.HD2WeaponDefinition}）。
     * <p>
     * <b>这个字段存在的意义是「把一个从来没有离开过 HD2Weapons 的数字带出去」。</b>
     * 在此之前，虫巢那套判定只能拿到「有个爆炸发生了」，拿不到「这一发能拆多少」，
     * 所以任何爆炸都按同一个默认值算。数值本身由 {@link HD2BlastEvent} 广播，
     * 判定（20 / 40 两个阈值 + 距离衰减）留在订阅方。
     */
    private int demolitionForce = DEFAULT_DEMOLITION_FORCE;
    private boolean fullRadiusDemolition;

    /** Keep full {@link #demolitionForce} across the entire blast radius without outer falloff. */
    public BlastEntity withFullRadiusDemolition(boolean fullRadius) {
        this.fullRadiusDemolition = fullRadius;
        return this;
    }

    /** True when demolition force does not decay toward the outer edge of this blast. */
    public boolean fullRadiusDemolition() {
        return fullRadiusDemolition;
    }

    /**
     * 爆炸没有声明拆毁值时用的值：<b>30</b>。
     * <p>
     * <b>30 不是随手挑的，它就是 HD2 wiki 给榴弹发射器（GL-21 / GP-31）和手雷的值。</b>
     * 它卡在虫洞的两个阈值<b>之间</b>：外壳 40 之下、内洞 20 之上。于是「没声明」的爆炸
     * 表现恰好就是一颗榴弹 —— <b>炸不开外壳，必须送进洞里</b>。
     * <p>
     * <b>失败方向是保守的那一边。</b> 未知武器被当成榴弹，而不是被当成地堡炸弹：
     * 打不开，而不是「本来打不开的东西被打开了」。反过来的默认值会让每一个没填表的武器
     * 都变成能拆外壳的东西，那才是静默的玩法破坏。
     * <p>
     * ⚠️ 本工作区的手雷（G-16 / G-12 / G-10 / G-13 / G-123）<b>根本不存在</b>
     * （无文件、无代码，见 {@code ADR-008} §2.2.2），所以它们走的就是这个默认值 ——
     * 而 30 对一颗手雷本来就是正确答案。这是选 30 的另一个好处。
     */
    public static final int DEFAULT_DEMOLITION_FORCE = 30;

    /** 这次爆炸的拆毁值（爆炸中心处）。 */
    public int demolitionForce() {
        return demolitionForce;
    }

    public float radius() {
        return radius;
    }

    /**
     * Inner radius: full damage AND full penetration inside this, both fall off outside.
     * <p>
     * <b>The value is the weapon's own HD2 {@code innerRadius}</b> when the caller supplied one
     * (see {@link #innerRadius}), and half the blast radius otherwise. Half is the historical
     * behaviour and is kept as the fallback so a blast armed without a value - the FLAK fuze,
     * anything predating the field - behaves exactly as it did.
     * <p>
     * This is the single source for both the damage break in {@link #detonate()} and the
     * penetration break in {@code AreaDamageHandler.explosionPenetration}, which the comments
     * on both sides promise fall at the same distance. Reading it from one place is what keeps
     * that promise true.
     */
    public double innerRadius() {
        if (innerRadius > 0.0F) {
            return Math.min(innerRadius, Math.max(0.5D, radius));
        }
        return Math.max(0.5D, radius) * 0.5D;
    }

    /** Who to credit, so kill attribution and the group AI still work. */
    private UUID ownerId;

    /**
     * Which weapon should be credited for a kill this blast causes.
     *
     * <p>Carried because the blast is the last thing still holding the answer when the
     * creature dies - see {@link KillCredit} for why the bullet itself cannot be used.
     * {@link KillCredit#NONE} for a blast armed without one, and the kill feed then stays
     * quiet rather than crediting a weapon that was never fired.
     */
    private KillCredit credit = KillCredit.NONE;

    /** The weapon (or stratagem) this blast credits. Never null. */
    @Override
    public KillCredit killCredit() {
        return credit;
    }

    private boolean detonated;

    /**
     * 只结算伤害，不播任何视觉与音效。
     * <p>
     * <b>为什么需要它。</b> HD2 的爆炸武器是"直接命中 + 爆炸"两段，本项目的 AC-8（325 + 150）
     * 和 CB-9（270 + 350）就是这么做的 —— 两个 {@code BlastEntity} 打在同一点上。
     * 但两段都播特效的话，玩家会看到两个同心冲击波环，读起来像"炸了两次"。
     * <p>
     * <b>为什么不是"只 arm 一个"。</b> 两段的半径与穿甲是独立参数（直接段是一个贴身小范围，
     * 爆炸段是大范围带衰减），合并成一个就表达不出"贴脸特别痛"这件事。
     * <p>
     * 只有战备的轨道打击在用（{@code StratagemService.executeCall}）；武器路径完全没碰，
     * 因此既有武器的表现逐字节不变。
     */
    private boolean quiet;

    public BlastEntity(EntityType<? extends BlastEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setInvulnerable(true);
    }

    /**
     * Arms a blast. It detonates on its first tick, i.e. after the current one ends.
     *
     * @param damage HD2 explosion damage at the centre
     * @param radius blast radius; damage falls off linearly from {@code radius / 2}
     */
    /**
     * Bounded ring window of recently armed HD2 blasts so same-tick multi-blasts never
     * overwrite each other and cause duplicate visuals from {@link FarBlastRelay}.
     * <p>
     * Only visual deduplication lives here; HD2 direct + explosion damage stays intact.
     */
    static final int RECENT_ARM_CAPACITY = 16;
    private static final Armed[] RECENT_ARMS = new Armed[RECENT_ARM_CAPACITY];
    private static int recentArmCursor = 0;

    static synchronized void recordRecentArm(Armed armed) {
        if (armed == null) return;
        RECENT_ARMS[recentArmCursor] = armed;
        recentArmCursor = (recentArmCursor + 1) % RECENT_ARM_CAPACITY;
    }

    static synchronized boolean hasRecentArm(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
            Vec3 pos, long tick, double maxDistSqr) {
        if (dim == null || pos == null) return false;
        for (Armed recent : RECENT_ARMS) {
            if (recent != null && recent.level() == dim
                    && recent.tick() == tick
                    && recent.pos().distanceToSqr(pos) < maxDistSqr) {
                return true;
            }
        }
        return false;
    }

    static synchronized void clearRecentArms() {
        java.util.Arrays.fill(RECENT_ARMS, null);
        recentArmCursor = 0;
    }

    /** {@code level}, where, and which tick. */
    record Armed(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> level,
                 Vec3 pos, long tick) {
    }

    public static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                  Entity owner) {
        return arm(level, pos, damage, radius, DEFAULT_PENETRATION, owner);
    }

    /**
     * Arms a blast with an explicit centre penetration.
     *
     * @param penetration AP at the centre; the outer ring uses {@code max(2, this - 1)}
     */
    /** The director this blast emits - built from the weapon so it matches TaCZ's copy. */
    private com.myhd2.hd2weapons.registry.HD2WeaponParticles.BlastParticleOptions director;
    /** Exact  preset, projectile flight axis, and surface normal for BlastVfxPayload v2. */
    private BlastPreset preset = BlastPreset.NEUTRAL;
    private Vec3 impactDir = new Vec3(0.0D, -1.0D, 0.0D);
    private Vec3 surfaceNormal = new Vec3(0.0D, 1.0D, 0.0D);
    private boolean entityHitFlag;
    private boolean wallHitFlag;

    /** Mark this blast as hitting a block face with the given outward normal (preserves projectile flightDir). */
    public BlastEntity withWallNormal(Vec3 outwardNormal) {
        if (outwardNormal != null && outwardNormal.lengthSqr() > 1.0E-6D) {
            this.surfaceNormal = outwardNormal.normalize();
            this.wallHitFlag = Math.abs(this.surfaceNormal.y) < 0.5D;
        }
        return this;
    }

    /** Mark this blast as directly striking a living entity / target carapace. */
    public BlastEntity withEntityHit() {
        this.entityHitFlag = true;
        return this;
    }

    public static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                  int penetration, Entity owner) {
        return arm(level, pos, damage, radius, penetration, owner, null);
    }

    /**
     * Named rather than overloaded.
     *
     * <p>An {@code arm(level, pos, damage, radius, owner, bullet)} overload would have been
     * ambiguous with the penetration one - Java picks by position, and {@code (Entity,
     * Entity)} against {@code (int, Entity)} resolved to the wrong one at the call site.
     *
     * @param bullet the TaCZ round that caused this, or null. Used only to pick the effect
     *               profile and tint, so a direct hit draws the SAME blast TaCZ draws -
     *               see {@link #emitEffects}.
     */
    public static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                  int penetration, Entity owner, Entity bullet) {
        return arm(level, pos, damage, radius, -1.0F, penetration, owner, bullet,
                KillCredit.of(bullet), DEFAULT_DEMOLITION_FORCE);
    }

    /**
     * Arms a blast with an explicit full-damage radius.
     *
     * @param innerRadius the weapon's HD2 {@code innerRadius}, or {@code <= 0} to fall back to
     *                    half of {@code radius}. See {@link #innerRadius()}.
     */
    public static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                  float innerRadius, int penetration, Entity owner,
                                  Entity bullet) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, bullet,
                KillCredit.of(bullet), DEFAULT_DEMOLITION_FORCE);
    }

    /**
     * Arms a blast whose cause is not a TaCZ round.
     *
     * <p><b>This is the entry point for anything that is not a bullet</b> - an orbital
     * stratagem, a scripted call-down, a future melee slam. It exists so those do not have to
     * invent a fake {@code EntityKineticBullet} to get into the damage path: they arm a blast
     * with an explicit {@link KillCredit} and the kill feed, the Terminid pipeline and the
     * visual director all treat it exactly like a shell.
     *
     * <p>Named rather than an overload of {@link #arm} on purpose. {@code arm(..., Entity
     * owner, KillCredit credit)} and {@code arm(..., Entity owner, Entity bullet)} would make
     * every existing call site that passes a literal {@code null} for the last argument
     * ambiguous, and Java would resolve it by picking whichever overload the positional types
     * happened to match - the same trap the bullet overload's own comment describes.
     */
    public static BlastEntity armCredited(ServerLevel level, Vec3 pos, float damage,
                                          float radius, int penetration, Entity owner,
                                          KillCredit credit) {
        return arm(level, pos, damage, radius, -1.0F, penetration, owner, null, credit, false,
                DEFAULT_DEMOLITION_FORCE);
    }

    /**
     * 战备用的入口：显式内半径 + 显式 {@link KillCredit}。
     *
     * <p><b>为什么必须再加一个工厂。</b> {@link #armCredited} 只给外半径，内半径只能走
     * "带 bullet"那条重载 —— 而战备没有 bullet。内半径不是可有可无的装饰：
     * HD2 的爆炸内半径是一个独立参数（本项目 14 把爆炸武器的内外半径比从 0.167 到 0.767），
     * 而且它<b>同时</b>决定伤害衰减的拐点和外圈穿甲的下调点。少了它，一个"中心全额、
     * 外圈衰减"的轨道打击会退化成"整个球体一律按 50% 拐点算"。
     *
     * <p>纯增量：既有重载一个都没动，只是把 {@code quiet=false} 补进内部链路。
     */
    public static BlastEntity armCredited(ServerLevel level, Vec3 pos, float damage,
                                          float radius, float innerRadius, int penetration,
                                          Entity owner, KillCredit credit) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, null, credit,
                false, DEFAULT_DEMOLITION_FORCE);
    }

    /**
     * 同上，但<b>不播视觉与音效</b>。
     *
     * <p>用于"直接命中"那一段：它和主爆炸在同一 tick、同一点触发，两段各自播特效
     * 就是两个同心环。伤害照常结算，只是不出声不冒烟 —— 见 {@link #quiet}。
     */
    public static BlastEntity armCreditedSilent(ServerLevel level, Vec3 pos, float damage,
                                                float radius, float innerRadius, int penetration,
                                                Entity owner, KillCredit credit) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, null, credit,
                true, DEFAULT_DEMOLITION_FORCE);
    }

    /**
     * 带<b>显式拆毁值</b>的版本 —— 武器路径（{@code ImpactExplosionHandler}）走这个。
     *
     * <p><b>为什么必须显式写出 {@code innerRadius}。</b> 拆毁值在参数表里紧跟在
     * {@code penetration} 之后，两者都是 {@code int}。如果省掉 {@code innerRadius} 去加一个
     * {@code arm(…, int penetration, int demolitionForce, Entity owner, Entity bullet)} 的短重载，
     * 它会和既有的 {@code arm(…, float innerRadius, int penetration, Entity owner, Entity bullet)}
     * <b>同为 8 个参数</b>：一个字面量 {@code 3} 在第 5 位上对后者是加宽转换、对前者是精确匹配，
     * 而 Java 的最具体规则（JLS 15.12.2.5 认子类型，不认加宽转换）判不出胜负 ——
     * <b>两个都适用就是编译错误</b>，不是"选一个"。
     * 这个坑本文件已经在 {@link #arm(ServerLevel, Vec3, float, float, int, Entity, Entity)}
     * 上踩过一次（见其注释里 "Java picks by position" 那段）。
     *
     * <p>所以带拆毁值的重载一律<b>保留 {@code innerRadius}、落在 9 个参数上</b>：多出来的一个
     * 参数让重载解析只靠参数个数就能定下来，不依赖任何类型加宽。不需要内半径时按本文件既有
     * 惯例传 {@code -1.0F}（含义是"未指定"，由 {@link #innerRadius()} 回退到外半径的一半）。
     *
     * @param demolitionForce 爆炸中心处的拆毁值；见 {@link #DEFAULT_DEMOLITION_FORCE}
     */
    public static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                  float innerRadius, int penetration, int demolitionForce,
                                  Entity owner, Entity bullet) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, bullet,
                KillCredit.of(bullet), false, demolitionForce);
    }

    /**
     * 同上，但用显式的 {@link KillCredit} —— <b>非子弹来源（战备）的入口</b>。
     *
     * <p>战备的拆毁值不在本次改动范围内（{@code ADR-008}：轨道 380 是 50），
     * 但载具必须现在就在：否则"拆毁值"这个字段对<b>整条战备路径</b>永远是默认值，
     * 而补上它又要再改一次这个热文件。今天没有任何调用方，纯增量。
     */
    public static BlastEntity armCredited(ServerLevel level, Vec3 pos, float damage,
                                          float radius, float innerRadius, int penetration,
                                          int demolitionForce, Entity owner,
                                          KillCredit credit) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, null, credit,
                false, demolitionForce);
    }

    /**
     * 同上，但<b>不播视觉与音效</b>（两段打击里"直接命中"那一段）。
     *
     * <p>⚠️ 它<b>照常发 {@link HD2BlastEvent}</b>：静默只是不冒烟不出声，伤害是真结算的。
     * 订阅方因此会在<b>同一 tick、同一中心</b>收到两次事件（直接命中段 + 主爆炸段）——
     * 见 {@link HD2BlastEvent} 类注释里的去重警告。
     */
    public static BlastEntity armCreditedSilent(ServerLevel level, Vec3 pos, float damage,
                                                float radius, float innerRadius, int penetration,
                                                int demolitionForce, Entity owner,
                                                KillCredit credit) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, null, credit,
                true, demolitionForce);
    }

    private static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                   float innerRadius, int penetration, Entity owner,
                                   Entity bullet, KillCredit credit, int demolitionForce) {
        return arm(level, pos, damage, radius, innerRadius, penetration, owner, bullet, credit,
                false, demolitionForce);
    }

    private static BlastEntity arm(ServerLevel level, Vec3 pos, float damage, float radius,
                                   float innerRadius, int penetration, Entity owner,
                                   Entity bullet, KillCredit credit, boolean quiet,
                                   int demolitionForce) {
        BlastEntity blast = new BlastEntity(com.myhd2.hd2weapons.registry
                .HD2WeaponEntities.BLAST.get(), level);
        blast.setPos(pos.x, pos.y, pos.z);
        blast.damage = damage;
        blast.radius = radius;
        blast.innerRadius = innerRadius;
        blast.penetration = penetration;
        blast.quiet = quiet;
        blast.demolitionForce = demolitionForce;
        blast.ownerId = owner == null ? null : owner.getUUID();
        blast.credit = credit == null ? KillCredit.NONE : credit;
        // Exact resource-ID preset resolution.
        net.minecraft.resources.ResourceLocation srcId = null;
        boolean flak = false;
        if (bullet instanceof com.tacz.guns.entity.EntityKineticBullet kb) {
            srcId = kb.getGunId();
            Vec3 dm = kb.getDeltaMovement();
            if (dm.lengthSqr() > 1.0E-6D) {
                blast.impactDir = dm.normalize();
            }
            if (owner != null) {
                flak = com.myhd2.hd2weapons.ammo.AmmoModeState.get(owner.getUUID())
                        == com.myhd2.hd2weapons.ammo.AmmoMode.FLAK
                        && com.myhd2.hd2weapons.data.HD2WeaponRegistry.supportsAmmoModes(srcId);
            }
            blast.entityHitFlag = false;
        }
        if (srcId == null && blast.credit != null && blast.credit.gunId() != null) {
            srcId = blast.credit.gunId();
        }
        blast.preset = BlastPreset.forId(srcId, flak);
        // Resolved HERE, not at emission time - the bullet is gone by then.
        var dir = com.myhd2.hd2weapons.HD2Weapons.blastDirector(radius, bullet);
        if (dir == null && srcId != null) {
            dir = com.myhd2.hd2weapons.HD2Weapons.blastDirectorForId(radius, srcId);
        }
        blast.director = dir;
        level.addFreshEntity(blast);
        // Remember where, so FarBlastRelay can tell "TaCZ's explosion is the one this blast
        // already covers" from "this is a separate explosion that needs its own effect".
        recordRecentArm(new Armed(level.dimension(), pos, level.getGameTime()));
        return blast;
    }

    // ------------------------------------------------------------------ entity plumbing

    @Override
    protected void defineSynchedData(net.minecraft.network.syncher.SynchedEntityData.Builder builder) {
        // Nothing is synced - the entity is server-only.
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.damage = tag.getFloat("Hd2BlastDamage");
        this.radius = tag.getFloat("Hd2BlastRadius");
        this.detonated = tag.getBoolean("Hd2BlastDone");
        if (tag.hasUUID("Hd2BlastOwner")) {
            this.ownerId = tag.getUUID("Hd2BlastOwner");
        }
        // A blast is armed and detonated within one tick, so this is only reachable for one
        // added at the very end of a tick that the autosave then lands on. Stored anyway:
        // a blast that came back unattributed would silently stop counting kills, which is
        // exactly the class of bug this whole file exists to close.
        if (tag.contains("Hd2BlastGun")) {
            this.credit = KillCredit.of(
                    net.minecraft.resources.ResourceLocation.tryParse(tag.getString("Hd2BlastGun")),
                    net.minecraft.resources.ResourceLocation.tryParse(
                            tag.getString("Hd2BlastGunDisplay")));
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putFloat("Hd2BlastDamage", this.damage);
        tag.putFloat("Hd2BlastRadius", this.radius);
        tag.putBoolean("Hd2BlastDone", this.detonated);
        if (this.ownerId != null) {
            tag.putUUID("Hd2BlastOwner", this.ownerId);
        }
        if (!this.credit.isEmpty()) {
            tag.putString("Hd2BlastGun", this.credit.gunId().toString());
            tag.putString("Hd2BlastGunDisplay", this.credit.gunDisplayId().toString());
        }
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    /**
     * Never rendered, and never even asked for a renderer.
     * <p>
     * No renderer is registered for this type on purpose, and a missing renderer is not
     * something the client tolerates gracefully. {@code clientTrackingRange 0} should stop
     * the entity reaching a client at all, but a single-player world shares the level
     * between both sides, so this closes that path too - {@code LevelRenderer} consults
     * {@code shouldRenderAtSqrDistance} before it ever looks up a renderer.
     */
    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        return false;
    }

    @Override
    public boolean shouldRender(double x, double y, double z) {
        return false;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide()) {
            return;
        }
        if (!detonated) {
            detonated = true;
            detonate();
        }
        discard();
    }

    // ------------------------------------------------------------------ the blast

    private void detonate() {
        if (!(this.level() instanceof ServerLevel level) || damage <= 0.0F) {
            return;
        }
        Vec3 centre = this.position();
        double r = Math.max(0.5D, radius);

        // ---------------------------------------------------------------------------
        // 把这次爆炸的**真实数值**广播出去（含拆毁值 demolitionForce）。
        //
        // 为什么必须由这里发：HD2 的爆炸**从不调用 Level#explode**（见类注释 ——
        // HD2 的伤害是绝对值，表达不成原版半径），所以一次 HD2 爆炸**根本不会产生
        // 原版的 ExplosionEvent.Detonate**。订阅原版事件的代码看不到这里的任何数字，
        // 于是"这一发能拆多少"在事件层没有答案。详见 HD2BlastEvent 的类注释。
        //
        // 成本：每一次引爆**一次** post，在受害者循环**之外**，循环里不分配任何东西 ——
        // detonate() 是热路径。事件对象本身是一次性的，投递完即被丢弃。
        //
        // 位置在 damage <= 0 的早退之后：一个不结算任何伤害的爆炸不广播。
        // ---------------------------------------------------------------------------
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new HD2BlastEvent(
                level, centre, (float) r, damage, demolitionForce, level.getGameTime(),
                quiet, fullRadiusDemolition, credit));

        emitEffects(level, centre, r);

        Entity owner = ownerId == null ? null : level.getEntity(ownerId);
        var box = new AABB(centre, centre).inflate(r);
        List<? extends Entity> victims = level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive);

        // Inner ring takes full damage; the outer ring falls off linearly to the blast edge.
        // HD2 models this the same way (100% inside, 99-0% outside).
        //
        // ⚠️ Read from innerRadius(), NOT `r * 0.5`. HD2's inner radius is a per-weapon number
        // whose ratio to the outer radius runs 0.167..0.767 across our 14 explosives, and this
        // value is also what AreaDamageHandler uses for the penetration break - the two are
        // documented to fall at the same distance, so there is exactly one place to read it.
        double inner = innerRadius();
        int hit = 0;
        boolean traceOn = com.myhd2.hd2core.debug.CombatTrace.combat();
        boolean logBlast = traceOn || HD2Weapons.logger().isDebugEnabled();
        StringBuilder detail = logBlast ? new StringBuilder() : null;
        for (Entity victim : victims) {
            // Distance to the victim's BOX, not to its centre.
            //
            // Measuring to the centre is wrong for anything bigger than a player, and wrong in
            // a way that reads as "the explosion has no range": a Hive Guard's box centre sits
            // roughly 1.5 blocks above the ground, so a rocket that lands AT ITS FEET already
            // measures ~1.5 of the 2.5 radius, and one that lands two blocks away measures
            // sqrt(2^2 + 1.5^2) = 2.5 - exactly the edge, for zero damage. The same offset
            // makes a blast one block above or below the target's feet read as "missed
            // entirely". An explosion's reach is a property of the surface it can touch, so
            // the nearest point of the box is the only honest measurement.
            double distance = Math.sqrt(victim.getBoundingBox().distanceToSqr(centre));
            if (distance > r) {
                if (detail != null) {
                    detail.append(String.format(" [%s OUT d=%.2f>r]", victim.getType(), distance));
                }
                continue;
            }
            float multiplier = distance <= inner
                    ? 1.0F
                    : (float) ((r - distance) / (r - inner));
            float amount = damage * multiplier;
            if (detail != null) {
                detail.append(String.format(" [%s d=%.2f m=%.2f -> %.0f]",
                        victim.getType(), distance, multiplier, amount));
            }
            if (amount <= 0.0F) {
                continue;
            }
            victim.invulnerableTime = 0; // HD2 has no 20-tick immunity window
            // NOTE: `hurt()` returns false here even when the damage LANDS, because the
            // Terminid pipeline zeroes the event amount after applying its own part damage.
            // So the count below is "hurt() said true", NOT "victims hit" - the per-victim
            // detail appended above is the part that actually tells you what happened.
            if (victim.hurt(level.damageSources().explosion(this, owner), amount)) {
                hit++;
            }
            if(victim instanceof LivingEntity living)applyKnockback(living, centre, r, distance, owner);
        }
        if (traceOn) {
            HD2Weapons.logger().info(
                    "[HD2Weapons] blast at ({}, {}, {}) dmg={} r={} inner={} demo={} -> {} in range, {} hurt{}",
                    String.format("%.1f", centre.x), String.format("%.1f", centre.y),
                    String.format("%.1f", centre.z), damage, radius,
                    String.format("%.2f", inner), demolitionForce, victims.size(), hit, detail);
        } else if (logBlast) {
            HD2Weapons.logger().debug(
                    "[HD2Weapons] blast at ({}, {}, {}) dmg={} r={} inner={} demo={} -> {} in range, {} hurt{}",
                    String.format("%.1f", centre.x), String.format("%.1f", centre.y),
                    String.format("%.1f", centre.z), damage, radius,
                    String.format("%.2f", inner), demolitionForce, victims.size(), hit, detail);
        }
    }

    private void emitEffects(ServerLevel level, Vec3 centre, double r) {
        // 静默段（战备的"直接命中"分量）什么都不播。见 quiet 字段的注释：
        // 它和主爆炸同 tick 同点，两段都播就是两个同心环。
        // 音效也一起跳过 —— 否则同一次打击会响两声。
        if (this.quiet) {
            return;
        }
        // ---------------------------------------------------------------------------
        // Sent per player with overrideLimiter = true, NOT through the plain
        // Level#sendParticles overload.
        //
        // That overload builds the packet with the limiter ON, and the limiter is what
        // decides who receives it:
        //     if (blockpos.closerToCenterThan(pos, force ? 512.0 : 32.0)) send(packet);
        // Thirty-two blocks. Past that a blast had damage and no visual at all - reported
        // as "from a distance you see absolutely nothing, but the damage still lands",
        // which is exactly what a dropped particle packet looks like: damage is resolved
        // server-side and never cared. TaCZ's own path reaches 192 blocks, so the two
        // routes disagreed about how far an explosion is visible.
        //
        // 512 is what the limiter itself allows at the top end; a player further away than
        // that cannot see the creature anyway.
        // ---------------------------------------------------------------------------
        // Same effect TaCZ draws, not a second one.
        //
        // A direct hit makes TaCZ explode AND arms this blast, so both used to emit - and
        // because this one was built with no weapon (tint 0) the player saw two rings, one
        // blue and one yellow. Suppressing this one entirely fixed the doubling and broke
        // something worse: whenever TaCZ's copy did not draw, NOTHING drew, reported as "a
        // direct hit swallows the explosion effect". Sharing the profile cannot half-apply.
        if (com.myhd2.hd2weapons.registry.HD2WeaponParticles.HD2_BLAST_ENABLED) {
            byte flags = 0;
            if (this.preset.defaultAirburst) flags |= BlastVfxPayload.FLAG_AIRBURST;
            if (this.entityHitFlag) flags |= BlastVfxPayload.FLAG_ENTITY_HIT;
            if (this.wallHitFlag) flags |= BlastVfxPayload.FLAG_WALL_HIT;
            var bp = net.minecraft.core.BlockPos.containing(centre.x, centre.y, centre.z);
            if (level.getFluidState(bp).is(net.minecraft.tags.FluidTags.WATER)) {
                flags |= BlastVfxPayload.FLAG_UNDERWATER;
            }
            int seed = (int) (level.getGameTime() * 31L + this.getId() * 17L);
            BlastVfxPayload.sendToLevel(level, BlastVfxPayload.nextEventId(),
                    this.preset, centre, (float) innerRadius(), (float) r,
                    this.impactDir, this.surfaceNormal, flags, seed);
        }

        // Audio dedup: orbital stratagems already play their -H
        // impact echo cue in StratagemService.armPayload (HD2WeaponSounds.shell), so never
        // stack a second main boom here.
        if (!this.preset.isOrbital()) {
            String blastSound = switch (this.preset) {
                case PLAS1, PLAS101, PLAS45, SG8P, QUASAR -> "sfx.blast_plasma";
                case GR8, AC7_APHE, AC7_FLAK -> "sfx.blast_at";
                case RL77_BURST -> "sfx.blast_airburst";
                case EAT411, ULTIMATUM -> "sfx.blast_nuke";
                default -> "sfx.blast_grenade";
            };
            float blastVol = r >= 10.0D ? 3.2F : r >= 6.0D ? 2.0F : 1.4F;
            level.playSound(null, centre.x, centre.y, centre.z,
                    net.minecraft.sounds.SoundEvent.createVariableRangeEvent(
                            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("myhd2audio", blastSound)),
                    SoundSource.PLAYERS, blastVol,
                    0.92F + level.getRandom().nextFloat() * 0.16F);
        }
    }

    /**
     * Emits one particle batch to EVERY player, with no distance filter at all.
     *
     * <p>Two limits had to come off to get here, and both were silent:
     *
     * <ol>
     *   <li>{@code Level#sendParticles} builds the packet with the limiter on, and the
     *       limiter reads {@code force ? 512.0 : 32.0} - thirty-two blocks.
     *   <li>Passing {@code force = true} raises it to 512, but that is still a ceiling
     *       written into vanilla, not a setting.
     * </ol>
     *
     * <p>So the packet is built by hand instead. An explosion is an event players are meant
     * to see happen, and "it was 600 blocks away so nobody saw it" is not a defensible
     * outcome. The client still culls by its own view frustum, which is unavoidable and
     * correct - what this removes is the server deciding not to tell them at all.
     */
    private static void sendToAll(ServerLevel level, net.minecraft.core.particles.ParticleOptions p,
                                  Vec3 centre, int count,
                                  double xd, double yd, double zd, double speed) {
        var packet = new net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket(
                p, true, centre.x, centre.y, centre.z,
                (float) xd, (float) yd, (float) zd, (float) speed, count);
        for (net.minecraft.server.level.ServerPlayer player : level.players()) {
            player.connection.send(packet);
        }
    }

    /** A shove away from the blast, weakening with distance. */
    private static void applyKnockback(LivingEntity victim, Vec3 centre, double r,
                                       double distance, Entity owner) {
        Vec3 push = victim.position().subtract(centre);
        if (push.lengthSqr() < 1.0E-6D) {
            return;
        }
        double strength = Math.max(0.0D, 1.0D - distance / r) * 0.6D;
        Vec3 delta = push.normalize().scale(strength);
        victim.push(delta.x, delta.y * 0.5D + 0.15D, delta.z);
        victim.hurtMarked = true;
    }
}
