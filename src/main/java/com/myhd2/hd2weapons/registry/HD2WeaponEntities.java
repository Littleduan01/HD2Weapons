package com.myhd2.hd2weapons.registry;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.combat.BlastEntity;
import com.myhd2.hd2weapons.combat.ShrapnelEntity;
import com.myhd2.hd2weapons.stratagem.entity.OrbitalShellEntity;
import com.myhd2.hd2weapons.stratagem.entity.StratagemBeaconEntity;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Entity types owned by HD2Weapons.
 * <p>
 * Registered here rather than in HD2Enemies because the dependency runs
 * HD2Enemies -> HD2Weapons, never the other way.
 */
public final class HD2WeaponEntities {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, HD2Weapons.MOD_ID);

    /**
     * AC7 FLAK fragment.
     * <p>
     * Sized small and given a generous tracking range: 30 of these fly out of every
     * burst, and without tracking they would be invisible to other players.
     */
    public static final DeferredHolder<EntityType<?>, EntityType<ShrapnelEntity>> SHRAPNEL =
            ENTITY_TYPES.register("shrapnel", () -> EntityType.Builder
                    .<ShrapnelEntity>of(ShrapnelEntity::new, MobCategory.MISC)
                    .sized(0.25f, 0.25f)
                    .clientTrackingRange(8)
                    .updateInterval(1)
                    .build(ResourceLocation.fromNamespaceAndPath(
                            HD2Weapons.MOD_ID, "shrapnel").toString()));

    /**
     * HD2 explosion carrier - see {@link BlastEntity} for why an entity is needed.
     * <p>
     * Zero size, never tracked by clients and never summonable: it exists for exactly one
     * server tick to hold a blast centre, so that the Terminid damage pipeline can resolve
     * which body part the explosion landed on. Its particles and sound are broadcast
     * explicitly, so nothing needs to reach the client as an entity.
     */
    public static final DeferredHolder<EntityType<?>, EntityType<BlastEntity>> BLAST =
            ENTITY_TYPES.register("blast", () -> EntityType.Builder
                    .<BlastEntity>of(BlastEntity::new, MobCategory.MISC)
                    .sized(0.0f, 0.0f)
                    .fireImmune()
                    .clientTrackingRange(0)
                    .noSummon()
                    .build(ResourceLocation.fromNamespaceAndPath(
                            HD2Weapons.MOD_ID, "blast").toString()));

    /**
     * 战备信标。
     * <p>
     * <b>与 {@link #BLAST} 正好相反：这个必须被客户端看见。</b> 它要飞、要落地、
     * 要在原地停住直到载荷打完，全程靠原版实体同步 —— 战备网络层因此不需要
     * "每 tick 发信标坐标"这种协议（明确禁止）。
     * <p>
     * {@code updateInterval(1)}：位置每 tick 同步一次。默认的 3 tick 会让信标在飞行中
     * 明显一跳一跳的，而它的飞行时间只有一两秒。
     * <p>
     * {@code clientTrackingRange(10)} 与敌人一致：信标是近距离投掷物，
     * 十格之外既看不见也没意义。
     * <p>
     * <b>不 {@code noSummon()}。</b> 调试时用 {@code /summon} 直接摆一个落地信标
     * 是排查"视觉对不对"的最快手段，禁掉它只会让人去改代码。
     */
    public static final DeferredHolder<EntityType<?>, EntityType<StratagemBeaconEntity>>
            STRATAGEM_BEACON = ENTITY_TYPES.register("stratagem_beacon", () -> EntityType.Builder
                    .<StratagemBeaconEntity>of(StratagemBeaconEntity::new, MobCategory.MISC)
                    .sized(0.25f, 0.25f)
                    .clientTrackingRange(10)
                    .updateInterval(1)
                    .build(ResourceLocation.fromNamespaceAndPath(
                            HD2Weapons.MOD_ID, "stratagem_beacon").toString()));

    /**
     * 轨道炮弹Ｉ展）。
     * <p>
     * <b>跟踪距离必须够大。</b> 它从 120 格高空打下来，用信标那套 {@code 10} 会在
     * 飞到一半时从客户端视野里消失 —— 玩家看到的是"炮弹凭空出现"。
     * {@code 16} 区块 = 256 格，覆盖整个弹道。
     * <p>
     * {@code updateInterval(1)}：速度可以到 3~4 格/tick，默认的 3 tick 同步会让弹道
     * 变成三段折线。
     */
    public static final DeferredHolder<EntityType<?>, EntityType<OrbitalShellEntity>>
            ORBITAL_SHELL = ENTITY_TYPES.register("orbital_shell", () -> EntityType.Builder
                    .<OrbitalShellEntity>of(OrbitalShellEntity::new, MobCategory.MISC)
                    .sized(0.5f, 0.5f)
                    .fireImmune()
                    .clientTrackingRange(16)
                    .updateInterval(1)
                    .build(ResourceLocation.fromNamespaceAndPath(
                            HD2Weapons.MOD_ID, "orbital_shell").toString()));

    /**
     * 超级驱逐舰Ｉ展）。
     * <p>
     * 布景实体：不碰撞、不拾取、无物理。跟踪距离同样要大 —— 它在 120 格高空。
     * {@code updateInterval(3)}：它移动很慢（跟随插值），不需要每 tick 同步位置。
     */
    public static final DeferredHolder<EntityType<?>, EntityType<SuperDestroyerEntity>>
            SUPER_DESTROYER = ENTITY_TYPES.register("super_destroyer", () -> EntityType.Builder
                    .<SuperDestroyerEntity>of(SuperDestroyerEntity::new, MobCategory.MISC)
                    .sized(24.0f, 8.0f)
                    .fireImmune()
                    .clientTrackingRange(16)
                    .updateInterval(3)
                    .build(ResourceLocation.fromNamespaceAndPath(
                            HD2Weapons.MOD_ID, "super_destroyer").toString()));

    private HD2WeaponEntities() {
    }

    public static void register(IEventBus modBus) {
        ENTITY_TYPES.register(modBus);
    }
}
