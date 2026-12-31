package com.myhd2.hd2weapons;

import com.myhd2.hd2weapons.command.Hd2WeaponCommand;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.slf4j.Logger;

/**
 * HD2Weapons - the MyHD2 weapon extension layer.
 * <p>
 * Responsibilities:
 * <ul>
 *     <li>TaCZ runtime API bridge</li>
 *     <li>HD2 weapon metadata</li>
 *     <li>Penetration / armor interaction</li>
 *     <li>Hit location investigation</li>
 *     <li>Debug commands</li>
 * </ul>
 * Explicitly NOT responsible for: models, animations, reload logic, sounds,
 * magazine behaviour or sprint - those belong to the TaCZ GunPack.
 * <p>
 * Dedicated server safe: no client-only class is referenced from common code.
 */
@Mod(HD2Weapons.MOD_ID)
public final class HD2Weapons {

    public static final String MOD_ID = "hd2weapons";
    public static final String FALLBACK_VERSION = "0.3.0";
    /** Kept in sync with gradle.properties mod_version; prefer {@link #version()} for runtime display. */
    public static final String VERSION = FALLBACK_VERSION;

    private static final Logger LOGGER = LogUtils.getLogger();

    public static String version() {
        try {
            return net.neoforged.fml.ModList.get().getModContainerById(MOD_ID)
                    .map(container -> String.valueOf(container.getModInfo().getVersion()))
                    .orElse(FALLBACK_VERSION);
        } catch (Throwable ignored) {
            return FALLBACK_VERSION;
        }
    }

    /**
     * Radius at which a FLAK round airbursts, in blocks.
     * <p>
     * Big enough that a round aimed at a charging Warrior detonates before reaching it (the
     * point of the round is to cover a group, not to hit one bug), small enough that it does
     * not go off the moment it leaves the barrel.
     */
    private static final double FLAK_FUSE_RADIUS = 3.0D;

    /**
     * Guns that always airburst, regardless of ammo mode.
     * <p>
     * The SG-8P Punisher Plasma is a proximity weapon by design: its projectile does ZERO
     * ballistic damage and the entire 225 damage comes from a fuse that detonates near an
     * enemy. HD2 has no "impact" behaviour to fall back on, so unlike the AC-7 there is no
     * mode to gate it on - it is always fused.
     */
    /** Fuse radius for always-fused weapons - HD2's plasma bolt detonates on approach. */
    private static final double ALWAYS_FUSE_RADIUS = 2.5D;

    private static final java.util.Set<net.minecraft.resources.ResourceLocation>
            ALWAYS_PROXIMITY_FUSED = java.util.Set.of(
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("zeta", "sg8p"));

    public HD2Weapons(IEventBus modBus, net.neoforged.fml.ModContainer modContainer) {
        // AddReloadListenerEvent fires on the NeoForge bus, not the mod bus.
        NeoForge.EVENT_BUS.addListener(HD2WeaponRegistry::onAddReloadListener);
        // PenetrationHandler, FlakFuzeHandler and ImpactExplosionHandler are registered via
        // @EventBusSubscriber(modid = HD2Weapons.MOD_ID); no manual NeoForge.EVENT_BUS.register needed.
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                Hd2WeaponCommand.register(event.getDispatcher()));

        // Ammo modes: per-player state, toggled by a client key and echoed back.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent
                .PlayerLoggedOutEvent event) ->
                com.myhd2.hd2weapons.ammo.AmmoModeState.forget(event.getEntity().getUUID()));

        // The proximity fuse is installed later - see installProximityFuse(). It CANNOT be
        // done here: merely referencing EntityKineticBullet triggers its static initialiser,
        // which builds an EntityType and therefore needs a writable registry. By mod
        // construction time the registry is already frozen, so the class load throws
        // "Registry is already frozen" and the whole mod fails to load.
        modBus.addListener(HD2Weapons::installProximityFuse);

        modBus.addListener(com.myhd2.hd2weapons.network.ToggleAmmoModePayload::register);

        // ------------------------------------------------------------------
        //  战备投送层（Stratagem Foundation）
        //
        // 落在 HD2Weapons 而不是新建模块，理由记在 STRATAGEM-FOUNDATION-AUDIT.md §A9：
        // 战备的伤害/归因/视觉全部依赖 BlastEntity + KillCredit，而它们就在这里；
        // 实体注册点、客户端按键、网络 payload 注册、渲染器注册四套样板也都在这里。
        // 新建模块只会多出一个 jar × 三端部署 + 一条新的构建顺序约束。
        // ------------------------------------------------------------------

        // 战备定义与载荷定义：datapack + config 覆盖层，加载期全量校验、原子替换快照。
        // 与 HD2WeaponRegistry 同构（同一份代码里已经有两个这样的 registry 了）。
        NeoForge.EVENT_BUS.addListener(
                com.myhd2.hd2weapons.stratagem.StratagemRegistry::onAddReloadListener);

        // 两个有界 payload：一个上行意图、一个下行权威状态。不参与 HD2Core 的握手协议版本。
        modBus.addListener(com.myhd2.hd2weapons.stratagem.network.StratagemNetworking::register);

        // 战备球（输入完成后塞进玩家主手的那一件）。
        com.myhd2.hd2weapons.registry.HD2WeaponItems.register(modBus);
        com.myhd2.hd2weapons.registry.HD2WeaponSounds.register(modBus);

        // 客户端配置（战备面板打开方式）。只在客户端注册 —— 专用服务端不该
        // 生成一个 hd2weapons-client.toml。
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
            modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT,
                    com.myhd2.hd2weapons.config.HD2WeaponClientConfig.SPEC);
        }

        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                com.myhd2.hd2weapons.stratagem.command.StratagemCommand
                        .register(event.getDispatcher()));

        // FLAK fragments need an entity type; registered here because the dependency
        // runs HD2Enemies -> HD2Weapons, never the reverse.
        com.myhd2.hd2weapons.registry.HD2WeaponEntities.register(modBus);

        // Blast particles. Registered here for the same dependency reason as the entities:
        // HD2Enemies -> HD2Weapons, never the reverse.
        com.myhd2.hd2weapons.registry.HD2WeaponParticles.register(modBus);

        // 自毁光源方块（战备的落点闪光 / 地火照明）。本 mod 的第一个方块与方块实体 ——
        // 引入它的理由见 TemporaryLightBlock：原版 Blocks.LIGHT 的"什么时候撤"
        // 只能记在内存里，崩溃就会残留。
        com.myhd2.hd2weapons.registry.HD2WeaponBlocks.register(modBus);

        installExplosionVisual();

        LOGGER.info("[HD2Weapons] {} initialised - TaCZ bridge + ammo modes + stratagems ready",
                version());
    }

    /**
     * Hands the FLAK proximity fuse to TaCZ's bullet so it detonates <b>in flight</b>.
     * <p>
     * This used to be a shoot-time burst: {@code FlakFuzeHandler} picked the nearest Terminid
     * to the firing line and exploded on the same tick the gun fired. That is not a proximity
     * fuse - the round never travelled - so at any normal range FLAK was indistinguishable
     * from APHE. The fuse now runs in {@code EntityKineticBullet.tick()} (patched TaCZ) and
     * is asked per bullet, which is what lets the answer depend on the shooter's ammo mode.
     * <p>
     * <b>Runs on FMLCommonSetup, not in the constructor.</b> Touching
     * {@code EntityKineticBullet} loads the class, and its static initialiser builds an
     * EntityType - which needs a writable registry. During mod construction the registry is
     * already frozen, so doing this in the constructor crashes the mod with
     * "Registry is already frozen". By common setup TaCZ has registered its entity types and
     * the class is initialised, so the field assignment is safe.
     * <p>
     * Returning 0 keeps TaCZ's default (impact only), so every other weapon is unaffected.
     */
    private static void installProximityFuse(
            net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent event) {
        com.tacz.guns.entity.EntityKineticBullet.proximityFuseRadius = bullet -> {
            if (!(bullet.getOwner() instanceof net.minecraft.server.level.ServerPlayer shooter)) {
                return 0.0D;
            }
            // Muzzle safety fuse: never detonate within 6 blocks of the shooter (prevents
            // tick-0 airbursts right at the barrel on nearby enemies, beacons, or dropped gear).
            if (bullet.position().distanceToSqr(shooter.getEyePosition()) < 36.0D) {
                return 0.0D;
            }
            net.minecraft.resources.ResourceLocation gunId = bullet.getGunId();
            if (gunId == null) {
                return 0.0D;
            }
            // Always-fused weapons first: they have no unfused mode to fall back on.
            if (ALWAYS_PROXIMITY_FUSED.contains(gunId)) {
                return ALWAYS_FUSE_RADIUS;
            }
            if (!com.myhd2.hd2weapons.data.HD2WeaponRegistry.supportsAmmoModes(gunId)) {
                return 0.0D;
            }
            return com.myhd2.hd2weapons.ammo.AmmoModeState.get(shooter.getUUID())
                    == com.myhd2.hd2weapons.ammo.AmmoMode.FLAK ? FLAK_FUSE_RADIUS : 0.0D;
        };
        LOGGER.info("[HD2Weapons] FLAK proximity fuse installed on TaCZ rounds (r={})",
                FLAK_FUSE_RADIUS);
    }

    public static Logger logger() {
        return LOGGER;
    }

    /**
     * Hands HD2's blast particles to TaCZ's projectile explosions.
     *
     * <p><b>Why this is needed at all.</b> {@link com.myhd2.hd2weapons.combat
     * .ImpactExplosionHandler} only listens to {@code EntityHurtByGunEvent}, so it fires
     * when a round hits a CREATURE. A shell into the ground - which is how these weapons
     * are normally used - never raises that event, so the mod-side blast never ran and what
     * the player saw was TaCZ's own vanilla explosion. Reported as "the grenade launcher,
     * Epoch, Ultimatum and Pacifier all still look vanilla".
     *
     * <p><b>Why the particles have to go through TaCZ rather than alongside it.</b>
     * {@code ExplodeUtil} builds the {@code ClientboundExplodePacket} by hand, and the
     * CLIENT is what draws the explosion from it. Spawning our own particles server-side
     * would put them on top of TaCZ's, not in place of them. The fork exposes the two
     * particle slots for exactly this (see MYHD2-PATCHES.md).
     *
     * <p><b>Which slot is which.</b> {@code ClientPacketListener#handleExplosion} emits the
     * SMALL particle ~16 times and the LARGE one ~1-2. So small carries the fireball shell
     * and large carries the single shockwave ring. Swapping them gives sixteen rings and
     * one forlorn fireball.
     *
     * <p><b>Wrapped in try/catch on purpose.</b> This reaches into a TaCZ class that only
     * exists in our fork. On upstream TaCZ the field is absent, and an unguarded reference
     * would take the whole mod down at construction time over a cosmetic feature - the
     * explosion would still work, it would just look vanilla.
     */
    public static com.myhd2.hd2weapons.registry.HD2WeaponParticles.BlastParticleOptions
            blastDirector(float radius, net.minecraft.world.entity.Entity exploder) {
        net.minecraft.resources.ResourceLocation id = null;
        if (exploder instanceof com.tacz.guns.entity.EntityKineticBullet bullet) {
            id = bullet.getGunId();
        }
        if (com.myhd2.hd2weapons.registry.HD2WeaponParticles.HD2_BLAST_ENABLED) {
            // Suppress TaCZ's duplicate explosion particle (returning null falls back to vanilla
            // EXPLOSION puffs); BlastVfxPayload is the sole primary visual channel.
            return new com.myhd2.hd2weapons.registry.HD2WeaponParticles.BlastParticleOptions(
                    0.0F, com.myhd2.hd2weapons.registry.HD2WeaponParticles.Sprite.FLASH, 1, false, 0);
        }
        return null;
    }

    /**
     * Builds the radius-matched director particle for legacy/fallback TaCZ particle slots.
     * Uses exact {@link com.myhd2.hd2weapons.combat.BlastPreset} mapping and pure 0xRRGGBB tint
     * (never packs metadata into color bits per ).
     */
    public static com.myhd2.hd2weapons.registry.HD2WeaponParticles.BlastParticleOptions
            blastDirectorForId(float radius, net.minecraft.resources.ResourceLocation id) {
        if (id == null) {
            return null;
        }
        var preset = com.myhd2.hd2weapons.combat.BlastPreset.forId(id, false);
        var sprite = switch (preset) {
            case PLAS1, PLAS101, PLAS45, SG8P, QUASAR ->
                    com.myhd2.hd2weapons.registry.HD2WeaponParticles.Sprite.ELECTRIC;
            case EAT411, ULTIMATUM, OPS, BARRAGE_380 ->
                    com.myhd2.hd2weapons.registry.HD2WeaponParticles.Sprite.FLASH;
            case NAPALM ->
                    com.myhd2.hd2weapons.registry.HD2WeaponParticles.Sprite.EMBER;
            default ->
                    com.myhd2.hd2weapons.registry.HD2WeaponParticles.Sprite.SHOCKWAVE;
        };
        return new com.myhd2.hd2weapons.registry.HD2WeaponParticles.BlastParticleOptions(
                radius, sprite, 12, true, preset.colorRgb & 0xFFFFFF);
    }

    private static void installExplosionVisual() {
        // Installed UNCONDITIONALLY, and that is the point of the null return: the hook
        // answers per weapon. A plasma round gets HD2's own electric blast; everything
        // else declines, TaCZ's nullSafe puts the vanilla particle back, and a community
        // explosion mod enhances that. Installing it only sometimes would have meant the
        // plasma weapons lost their effect the moment the community mod was present.
        try {
            // Both slots get the same DIRECTOR. Vanilla picks between them by radius
            // (Explosion#finalizeExplosion: large when radius >= 2.0 and the blast
            // interacts with blocks), but the director builds the whole effect either way,
            // so which slot fires does not matter - only that both are ours.
            com.tacz.guns.util.block.ProjectileExplosion.myhd2SmallParticles =
                    HD2Weapons::blastDirector;
            com.tacz.guns.util.block.ProjectileExplosion.myhd2LargeParticles =
                    HD2Weapons::blastDirector;
            LOGGER.info("[HD2Weapons] HD2 blast particles installed on TaCZ projectile explosions");
        } catch (Throwable t) {
            LOGGER.warn("[HD2Weapons] TaCZ fork does not expose the explosion particle slots "
                    + "({}) - gun explosions will keep TaCZ's vanilla look", t.toString());
        }
    }
}
