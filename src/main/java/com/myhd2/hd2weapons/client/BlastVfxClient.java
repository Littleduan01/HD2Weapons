package com.myhd2.hd2weapons.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.myhd2.hd2core.client.vfx.HD2VfxMesh;
import com.myhd2.hd2core.client.vfx.HD2VfxPipeline;
import com.myhd2.hd2core.client.vfx.HD2VfxQuality;
import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.combat.BlastPreset;
import com.myhd2.hd2weapons.combat.BlastVfxPayload;
import com.myhd2.hd2weapons.registry.HD2WeaponParticles;
import com.myhd2.hd2weapons.stratagem.client.ScreenShake;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 100% Original Real-Time GLSL 3D Explosion VFX Engine.
 *
 * <p>Powered by HD2Core's unified {@link HD2VfxPipeline} (batched Selective Bloom + batched
 * Screen-Space Shockwave Refraction & Heat Haze). Zero Explosive Enhancement dependency.
 *
 * <ul>
 *   <li>Strict 1:1 damage radius alignment: luminous fireball / lethal core expands to exact
 *       server {@code innerRadius}; ground/wall/air shockwave ring and screen-space refraction
 *       front reach exact server {@code outerRadius}.</li>
 *   <li>7 reusable weapon/stratagem families: Orbital Heavy (380mm with drifting charred ash &
 *       fallout), Orbital Napalm, Heavy Demolition (EAT-411 / Ultimatum), Shaped-Charge Anti-Tank
 *       HEAT (RPG-7 / GR-8 / AC-7 APHE with coaxial supersonic metal jet & spall), Shared Grenade
 *       HE (GL-21 / M320 / GP-31 / AR-21 GL / Crossbow / Hand Grenades), Airburst Flak, and
 *       Energy Plasma / Corrosive Gas.</li>
 *   <li>Toggleable 3D damage-volume wireframe command {@code /hd2blastdebug [on|off]} matching
 *       {@code /hd2biledebug} for frame-by-frame visual vs damage radius verification.</li>
 * </ul>
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID, value = Dist.CLIENT)
public final class BlastVfxClient {

    private static final int DEDUP_MAX = 2048;
    private static final long DEDUP_TTL_TICKS = 40L;
    private static final int MAX_ACTIVE_BLASTS = 48;
    private static final int MAX_DEBUG_RECORDS = 24;
    private static final int DEBUG_TTL_TICKS = 60;

    private static final Map<ResourceKey<Level>, LinkedHashMap<Long, Long>> SEEN_BY_WORLD = new HashMap<>();
    private static final Deque<ActiveBlast> ACTIVE = new ArrayDeque<>();
    private static final ThreadLocal<BlockPos.MutableBlockPos> TICK_BLOCK_POS =
            ThreadLocal.withInitial(() -> new BlockPos.MutableBlockPos());
    private static final Deque<DebugVolume> DEBUG_VOLUMES = new ArrayDeque<>();

    private static ShaderInstance blastShader;
    private static boolean shaderFailed;
    private static VertexBuffer vboAlpha;
    private static VertexBuffer vboEmissive;
    private static int wrappedNoiseTexId = -1;
    private static final ResourceLocation NOISE_TEX = ResourceLocation.fromNamespaceAndPath(
            HD2Weapons.MOD_ID, "textures/vfx/blast_noise.png");
    private static boolean debugWireframe = false;

    private enum Surface {
        AIR, WATER, METAL, ROCK, SAND_DIRT, BUG
    }

    private BlastVfxClient() {
    }

    public static boolean isDebugWireframeOn() {
        return debugWireframe;
    }

    @EventBusSubscriber(modid = HD2Weapons.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        private Setup() {
        }

        @SubscribeEvent
        public static void init(FMLClientSetupEvent event) {
            BlastVfxPayload.clientHandler = BlastVfxClient::play;
        }
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        blastShader = null;
        shaderFailed = false;
        releaseVbos();
        try {
            event.registerShader(new ShaderInstance(
                    event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "blast_vfx"),
                    BlastMeshBatch.FORMAT), shader -> blastShader = shader);
        } catch (IOException | RuntimeException ex) {
            shaderFailed = true;
            HD2Weapons.logger().warn("[HD2Weapons] blast_vfx shader failed to load; using fallback", ex);
        }
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("hd2blastdebug")
                        .executes(c -> {
                            debugWireframe = !debugWireframe;
                            say(debugWireframe
                                    ? "爆炸伤害范围调试线框：开（红=满伤内半径 黄=衰减归零外半径 紫=弹丸入射轴 青=命中表面法线）"
                                    : "爆炸伤害范围调试线框：关");
                            return 1;
                        })
                        .then(Commands.literal("on").executes(c -> {
                            debugWireframe = true;
                            say("爆炸伤害范围调试线框：开");
                            return 1;
                        }))
                        .then(Commands.literal("off").executes(c -> {
                            debugWireframe = false;
                            say("爆炸伤害范围调试线框：关");
                            return 1;
                        })));
    }

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[hd2blastdebug] " + msg), false);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        SEEN_BY_WORLD.clear();
        ACTIVE.clear();
        DEBUG_VOLUMES.clear();
        ScreenShake.reset();
        if (event.getConnection() == null || !event.getConnection().isConnected()) {
            releaseVbos();
        }
    }

    private static void ensureVbos() {
        if (vboAlpha == null) {
            vboAlpha = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
        }
        if (vboEmissive == null) {
            vboEmissive = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
        }
    }

    private static void releaseVbos() {
        if (vboAlpha != null) {
            vboAlpha.close();
            vboAlpha = null;
        }
        if (vboEmissive != null) {
            vboEmissive.close();
            vboEmissive = null;
        }
        wrappedNoiseTexId = -1;
    }

    @SubscribeEvent
    public static void onWorldUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel cl) {
            SEEN_BY_WORLD.remove(cl.dimension());
            ACTIVE.clear();
            DEBUG_VOLUMES.clear();
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            if (!ACTIVE.isEmpty()) ACTIVE.clear();
            if (!DEBUG_VOLUMES.isEmpty()) DEBUG_VOLUMES.clear();
            return;
        }
        Iterator<ActiveBlast> it = ACTIVE.iterator();
        while (it.hasNext()) {
            if (!it.next().tick(level)) {
                it.remove();
            }
        }
        Iterator<DebugVolume> dit = DEBUG_VOLUMES.iterator();
        while (dit.hasNext()) {
            if (++dit.next().age > DEBUG_TTL_TICKS) {
                dit.remove();
            }
        }
    }

    // ------------------------------------------------------------------ Data Models

    private static final class DebugVolume {
        final Vec3 center;
        final float innerR;
        final float outerR;
        final Vec3 flightDir;
        final Vec3 surfaceNormal;
        int age;

        DebugVolume(Vec3 center, float innerR, float outerR, Vec3 flightDir, Vec3 surfaceNormal) {
            this.center = center;
            this.innerR = innerR;
            this.outerR = outerR;
            this.flightDir = flightDir;
            this.surfaceNormal = surfaceNormal;
        }
    }

    private static final class SparkNode {
        double px, py, pz, x, y, z, vx, vy, vz;
        float radius;
        float stretch;
        float r, g, b;
        float gravity;
        float drag;
        int age;
        int maxAge;
        boolean bounced;
        boolean emissive;

        SparkNode(Vec3 pos, Vec3 vel, float radius, float stretch,
                  float r, float g, float b, float gravity, float drag, int maxAge, boolean emissive) {
            this.px = pos.x; this.py = pos.y; this.pz = pos.z;
            this.x = pos.x; this.y = pos.y; this.z = pos.z;
            this.vx = vel.x; this.vy = vel.y; this.vz = vel.z;
            this.radius = radius;
            this.stretch = stretch;
            this.r = r;
            this.g = g;
            this.b = b;
            this.gravity = gravity;
            this.drag = drag;
            this.maxAge = maxAge;
            this.emissive = emissive;
        }

        boolean tick(ClientLevel level) {
            this.px = this.x;
            this.py = this.y;
            this.pz = this.z;
            if (++this.age > this.maxAge) return false;
            double nvx = this.vx * drag;
            double nvy = (this.vy - gravity) * drag;
            double nvz = this.vz * drag;
            double nx = this.x + nvx;
            double ny = this.y + nvy;
            double nz = this.z + nvz;
            int bx = (int) Math.floor(nx), by = (int) Math.floor(ny), bz = (int) Math.floor(nz);
            BlockPos.MutableBlockPos bp = TICK_BLOCK_POS.get().set(bx, by, bz);
            if (level.hasChunkAt(bp) && !level.getBlockState(bp).getCollisionShape(level, bp).isEmpty()) {
                if (this.bounced) return false;
                this.bounced = true;
                int pbx = (int) Math.floor(this.x), pby = (int) Math.floor(this.y), pbz = (int) Math.floor(this.z);
                double dvx = bx != pbx ? -nvx * 0.40D : nvx * 0.62D;
                double dvy = by != pby ? -nvy * 0.35D : nvy * 0.62D;
                double dvz = bz != pbz ? -nvz * 0.40D : nvz * 0.62D;
                this.vx = dvx; this.vy = dvy; this.vz = dvz;
                this.x += dvx * 0.30D;
                this.y += dvy * 0.30D;
                this.z += dvz * 0.30D;
            } else {
                this.vx = nvx; this.vy = nvy; this.vz = nvz;
                this.x = nx; this.y = ny; this.z = nz;
            }
            return true;
        }
    }

    private static final class SmokePuff {
        double px, py, pz, x, y, z, vx, vy, vz;
        float startSize;
        float endSize;
        float r, g, b;
        float peakAlpha;
        float initialCoreGlow;
        float buoyancy;
        float drag;
        int delayTicks;
        int age;
        int maxAge;

        SmokePuff(Vec3 pos, Vec3 vel, float startSize, float endSize,
                  float r, float g, float b, float peakAlpha, float initialCoreGlow,
                  float buoyancy, float drag, int delayTicks, int maxAge) {
            this.px = pos.x; this.py = pos.y; this.pz = pos.z;
            this.x = pos.x; this.y = pos.y; this.z = pos.z;
            this.vx = vel.x; this.vy = vel.y; this.vz = vel.z;
            this.startSize = startSize;
            this.endSize = endSize;
            this.r = r;
            this.g = g;
            this.b = b;
            this.peakAlpha = peakAlpha;
            this.initialCoreGlow = initialCoreGlow;
            this.buoyancy = buoyancy;
            this.drag = drag;
            this.delayTicks = delayTicks;
            this.maxAge = maxAge;
        }

        boolean tick() {
            if (this.delayTicks > 0) {
                this.delayTicks--;
                return true;
            }
            this.px = this.x;
            this.py = this.y;
            this.pz = this.z;
            if (++this.age > this.maxAge) return false;
            this.vx *= drag;
            this.vy = this.vy * drag + buoyancy;
            this.vz *= drag;
            this.x += this.vx;
            this.y += this.vy;
            this.z += this.vz;
            return true;
        }
    }

    private static final class AshFlake {
        double px, py, pz, x, y, z, vx, vy, vz;
        float size;
        float emberGlow;
        float flutterPhase;
        int age;
        int maxAge;

        AshFlake(Vec3 pos, Vec3 vel, float size, float emberGlow, float flutterPhase, int maxAge) {
            this.px = pos.x; this.py = pos.y; this.pz = pos.z;
            this.x = pos.x; this.y = pos.y; this.z = pos.z;
            this.vx = vel.x; this.vy = vel.y; this.vz = vel.z;
            this.size = size;
            this.emberGlow = emberGlow;
            this.flutterPhase = flutterPhase;
            this.maxAge = maxAge;
        }

        boolean tick() {
            this.px = this.x;
            this.py = this.y;
            this.pz = this.z;
            if (++this.age > this.maxAge) return false;
            double swX = Math.sin(this.age * 0.22D + this.flutterPhase) * 0.018D;
            double swZ = Math.cos(this.age * 0.19D - this.flutterPhase) * 0.018D;
            double ny = Math.max(-0.045D, this.vy * 0.91D - 0.0085D);
            this.vx = this.vx * 0.92D + swX;
            this.vy = ny;
            this.vz = this.vz * 0.92D + swZ;
            this.x += this.vx;
            this.y += this.vy;
            this.z += this.vz;
            return true;
        }
    }

    private static final class SubFlash {
        final Vec3 offset;
        final float radius;
        final float startTick;
        final float lifeTicks;

        SubFlash(Vec3 offset, float radius, float startTick, float lifeTicks) {
            this.offset = offset;
            this.radius = radius;
            this.startTick = startTick;
            this.lifeTicks = lifeTicks;
        }
    }

    private static final class ActiveBlast {
        final BlastPreset preset;
        final Vec3 center;
        final Vec3 rawCenter;
        final float innerR;
        final float outerR;
        final Vec3 flightDir;
        final Vec3 surfaceNormal;
        final Surface surface;
        final boolean wallHit;
        final boolean airborne;
        final float seedPhase;
        final float flashLife;
        final float coreLife;
        final float waveLife;
        final float jetLife;
        final float heatHazeLife;
        final List<SparkNode> sparks;
        final List<SmokePuff> smoke;
        final List<AshFlake> ash;
        final List<SubFlash> subFlashes;
        int ageTicks;

        ActiveBlast(BlastPreset preset, Vec3 center, Vec3 rawCenter, float innerR, float outerR,
                    Vec3 flightDir, Vec3 surfaceNormal, Surface surface, boolean wallHit,
                    RandomSource rng, float densityScale) {
            this.preset = preset;
            this.center = center;
            this.rawCenter = rawCenter;
            this.innerR = innerR;
            this.outerR = outerR;
            this.flightDir = flightDir;
            this.surfaceNormal = surfaceNormal;
            this.surface = surface;
            this.wallHit = wallHit;
            this.airborne = (surface == Surface.AIR);
            this.seedPhase = rng.nextFloat() * 20.0F;

            // Tuned phase durations per family (ticks; 20 ticks = 1s).
            switch (preset.family) {
                case ORBITAL_HEAVY -> {
                    boolean is380 = (preset == BlastPreset.BARRAGE_380);
                    this.flashLife = is380 ? 7.2F : 5.5F;
                    this.coreLife = is380 ? 24.0F : 16.0F;
                    this.waveLife = is380 ? 15.0F : 12.0F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = is380 ? 50.0F : 36.0F;
                }
                case ORBITAL_NAPALM -> {
                    this.flashLife = 4.2F;
                    this.coreLife = 28.0F;
                    this.waveLife = 15.0F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = 72.0F;
                }
                case HEAVY_DEMOLITION -> {
                    this.flashLife = 6.0F;
                    this.coreLife = 18.0F;
                    this.waveLife = 14.0F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = 40.0F;
                }
                case SHAPED_CHARGE_AT -> {
                    this.flashLife = 3.2F;
                    this.coreLife = 7.0F;
                    this.waveLife = 6.5F;
                    this.jetLife = 7.5F;
                    this.heatHazeLife = 16.0F;
                }
                case AIRBURST_FLAK -> {
                    this.flashLife = 3.2F;
                    this.coreLife = 6.0F;
                    this.waveLife = 6.5F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = 0.0F;
                }
                case ENERGY_PLASMA -> {
                    boolean isEpoch = (preset == BlastPreset.PLAS45);
                    boolean isSg8p = (preset == BlastPreset.SG8P);
                    this.flashLife = isEpoch ? 5.2F : 4.2F;
                    this.coreLife = isEpoch ? 11.5F : (isSg8p ? 9.5F : 8.0F);
                    this.waveLife = isEpoch ? 10.0F : 8.2F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = isEpoch ? 18.0F : 10.0F;
                }
                case LASER_HEAVY -> {
                    // LAS-99 Quasar Cannon: iconic golden-yellow laser explosion orb + focused solar lance!
                    this.flashLife = 6.0F;
                    this.coreLife = 14.0F;
                    this.waveLife = 11.5F;
                    this.jetLife = 10.5F;
                    this.heatHazeLife = 32.0F;
                }
                case CORROSIVE_GAS -> {
                    this.flashLife = 3.0F;
                    this.coreLife = 6.0F;
                    this.waveLife = 9.0F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = 0.0F;
                }
                default -> { // GRENADE_HE
                    this.flashLife = 3.5F;
                    this.coreLife = 9.0F;
                    this.waveLife = 8.0F;
                    this.jetLife = 0.0F;
                    this.heatHazeLife = 14.0F;
                }
            }

            this.sparks = new ArrayList<>();
            this.smoke = new ArrayList<>();
            this.ash = new ArrayList<>();
            this.subFlashes = new ArrayList<>();

            populateParticles(rng, densityScale);
        }

        private void populateParticles(RandomSource rng, float scale) {
            if (surface == Surface.WATER) {
                populateUnderwater(rng, scale);
                return;
            }
            switch (preset.family) {
                case ORBITAL_HEAVY -> populateOrbitalHeavy(rng, scale);
                case ORBITAL_NAPALM -> populateNapalm(rng, scale);
                case HEAVY_DEMOLITION -> populateHeavyDemo(rng, scale);
                case SHAPED_CHARGE_AT -> populateShapedChargeAT(rng, scale);
                case AIRBURST_FLAK -> populateAirburst(rng, scale);
                case ENERGY_PLASMA -> populatePlasma(rng, scale);
                case LASER_HEAVY -> populateLaserHeavy(rng, scale);
                case CORROSIVE_GAS -> populateCorrosive(rng, scale);
                default -> populateGrenadeHe(rng, scale);
            }
        }

        private void populateUnderwater(RandomSource rng, float scale) {
            int bubbles = Math.max(6, Math.round(22 * scale));
            for (int i = 0; i < bubbles; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double dist = Math.sqrt(rng.nextDouble()) * outerR * 0.80D;
                Vec3 p = center.add(Math.cos(ang) * dist, 0.2D + rng.nextDouble() * 0.8D, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * 0.05D, 0.14D + rng.nextDouble() * 0.18D, Math.sin(ang) * 0.05D),
                        0.28F + rng.nextFloat() * 0.22F, 0.65F + rng.nextFloat() * 0.45F,
                        0.72F, 0.94F, 1.00F, 0.55F, 0.0F, 0.012F, 0.94F, rng.nextInt(3), 20 + rng.nextInt(16)));
            }
            int drops = Math.max(6, Math.round(16 * scale));
            for (int i = 0; i < drops; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double spd = 0.22D + rng.nextDouble() * 0.36D;
                sparks.add(new SparkNode(center.add(0, 0.4D, 0),
                        new Vec3(Math.cos(ang) * spd, 0.45D + rng.nextDouble() * 0.42D, Math.sin(ang) * spd),
                        0.08F, 2.4F, 0.72F, 0.95F, 1.00F, 0.048F, 0.95F, 14 + rng.nextInt(8), false));
            }
        }

        private void populateOrbitalHeavy(RandomSource rng, float scale) {
            boolean is380 = (preset == BlastPreset.BARRAGE_380);
            // Towering artillery smoke column (380mm climbs high into a dramatic mushroom stem + crown!).
            int colPuffs = Math.max(10, Math.round((is380 ? 30 : 18) * scale));
            for (int i = 0; i < colPuffs; i++) {
                float frac = i / (float) Math.max(1, colPuffs - 1);
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double spread = innerR * (is380 ? (0.24D + frac * 0.68D) : (0.16D + frac * 0.42D));
                double heightSpan = is380 ? outerR * 1.48D : outerR * 0.92D;
                Vec3 p = center.add(Math.cos(ang) * spread, 0.7D + frac * heightSpan, Math.sin(ang) * spread);
                float baseSz = Math.min(is380 ? 6.2F : 4.8F, innerR * (is380 ? (0.55F + frac * 0.60F) : (0.45F + frac * 0.48F)));
                float shade = is380 ? (0.22F + rng.nextFloat() * 0.14F) : (0.34F + rng.nextFloat() * 0.14F);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * (is380 ? 0.11D : 0.05D), (is380 ? 0.18D : 0.12D) + frac * 0.14D, Math.sin(ang) * (is380 ? 0.11D : 0.05D)),
                        baseSz * 0.68F, baseSz * 1.58F,
                        shade * 1.08F, shade * 0.96F, shade * 0.86F,
                        is380 ? 0.68F : 0.58F, frac < 0.60F ? 0.90F : 0.35F,
                        is380 ? 0.011F : 0.008F, 0.94F, 1 + i / 5, (is380 ? 68 : 52) + rng.nextInt(30)));
            }
            // High 380mm billowing mushroom crown ring lit from underneath by the towering fireball.
            if (is380) {
                int crown = Math.max(8, Math.round(16 * scale));
                double crownY = outerR * 1.18D;
                for (int i = 0; i < crown; i++) {
                    double ang = (Math.PI * 2.0D * i) / crown + rng.nextDouble() * 0.25D;
                    double rad = innerR * (0.58D + rng.nextDouble() * 0.55D);
                    Vec3 p = center.add(Math.cos(ang) * rad, crownY + rng.nextDouble() * 3.2D, Math.sin(ang) * rad);
                    smoke.add(new SmokePuff(p,
                            new Vec3(Math.cos(ang) * 0.18D, 0.10D + rng.nextDouble() * 0.08D, Math.sin(ang) * 0.18D),
                            2.4F, 5.4F, 0.28F, 0.24F, 0.22F, 0.64F, 0.72F,
                            0.006F, 0.93F, 4 + i / 4, 64 + rng.nextInt(28)));
                }
            }
            // Ground-skimming outer dust collar reaching toward outerRadius (kept low so vision clears).
            int skirt = Math.max(8, Math.round((is380 ? 22 : 16) * scale));
            for (int i = 0; i < skirt; i++) {
                double ang = (Math.PI * 2.0D * i) / skirt + rng.nextDouble() * 0.25D;
                double dist = outerR * (0.42D + rng.nextDouble() * 0.52D);
                Vec3 p = center.add(Math.cos(ang) * dist, 0.50D, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * (is380 ? 0.22D : 0.16D), 0.04D + rng.nextDouble() * 0.05D, Math.sin(ang) * (is380 ? 0.22D : 0.16D)),
                        is380 ? 1.45F : 1.15F, is380 ? 3.20F : 2.55F, 0.44F, 0.39F, 0.34F, 0.48F, 0.22F, 0.002F, 0.90F, 2, 28 + rng.nextInt(16)));
            }
            // High incandescent ember & shrapnel fountain.
            int sparkCount = Math.max(12, Math.round((is380 ? 46 : 24) * scale));
            for (int i = 0; i < sparkCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double hSpd = (0.38D + rng.nextDouble() * (is380 ? 0.95D : 0.75D)) * Math.min(2.1D, outerR / 9.5D);
                double vSpd = is380 ? (0.65D + rng.nextDouble() * 1.15D) : (0.48D + rng.nextDouble() * 0.82D);
                sparks.add(new SparkNode(center.add(0, 0.8D, 0),
                        new Vec3(Math.cos(ang) * hSpd, vSpd, Math.sin(ang) * hSpd),
                        (is380 ? 0.075F : 0.055F) + rng.nextFloat() * 0.055F, is380 ? 4.4F : 3.6F,
                        1.00F, 0.76F, 0.24F, 0.045F, 0.95F, (is380 ? 22 : 18) + rng.nextInt(18), true));
            }
            // Drifting battlefield ash & glowing charred fallout flakes (signature 380mm atmosphere!).
            int ashCount = Math.max(10, Math.round((is380 ? 58 : 20) * scale));
            for (int i = 0; i < ashCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double rad = Math.sqrt(rng.nextDouble()) * outerR * 0.98D;
                double yOff = 1.5D + rng.nextDouble() * outerR * (is380 ? 1.38D : 0.95D);
                Vec3 p = center.add(Math.cos(ang) * rad, yOff, Math.sin(ang) * rad);
                float ember = (i % 3 != 2) ? (0.50F + rng.nextFloat() * 0.50F) : 0.0F;
                ash.add(new AshFlake(p,
                        new Vec3(Math.cos(ang) * (0.05D + rng.nextDouble() * 0.14D),
                                0.10D + rng.nextDouble() * 0.22D,
                                Math.sin(ang) * (0.05D + rng.nextDouble() * 0.14D)),
                        0.14F + rng.nextFloat() * 0.18F, ember, rng.nextFloat() * 6.28F,
                        64 + rng.nextInt(54)));
            }
        }

        private void populateNapalm(RandomSource rng, float scale) {
            // 1. Thick, oily pitch-black petroleum smoke billowing directly off the blazing napalm carpet.
            int oilPuffs = Math.max(12, Math.round(26 * scale));
            for (int i = 0; i < oilPuffs; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double dist = Math.sqrt(rng.nextDouble()) * outerR * 0.84D;
                double y0 = 0.8D + rng.nextDouble() * 2.2D;
                Vec3 p = center.add(Math.cos(ang) * dist, y0, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * 0.05D, 0.10D + rng.nextDouble() * 0.11D, Math.sin(ang) * 0.05D),
                        1.15F, 3.35F, 0.09F, 0.08F, 0.08F, 0.78F, 1.00F,
                        0.008F, 0.94F, 1 + i / 5, 56 + rng.nextInt(28)));
            }
            // 2. Low-slung rolling burning napalm fire billows hugging the entire outerRadius burn zone.
            int fireBillows = Math.max(8, Math.round(16 * scale));
            for (int i = 0; i < fireBillows; i++) {
                double ang = (Math.PI * 2.0D * i) / fireBillows + rng.nextDouble() * 0.35D;
                double dist = outerR * (0.20D + rng.nextDouble() * 0.72D);
                Vec3 p = center.add(Math.cos(ang) * dist, 0.35D + rng.nextDouble() * 0.75D, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * 0.04D, 0.035D + rng.nextDouble() * 0.04D, Math.sin(ang) * 0.04D),
                        1.05F, 2.35F, 0.98F, 0.34F, 0.05F, 0.54F, 1.00F,
                        0.003F, 0.92F, i / 4, 44 + rng.nextInt(26)));
            }
            // 3. Signature viscous jellied napalm globs: thick, heavy, sticky liquid-fire arcs splashing to outerRadius!
            int drops = Math.max(18, Math.round(38 * scale));
            for (int i = 0; i < drops; i++) {
                double ang = (Math.PI * 2.0D * i) / drops + (rng.nextDouble() - 0.5D) * 0.25D;
                // Spread speeds so heavy gel ribbons paint the full ground radius from innerR to outerR.
                double spd = (0.24D + rng.nextDouble() * 0.62D) * Math.max(0.85D, outerR / 8.2D);
                double vy = 0.26D + rng.nextDouble() * 0.54D;
                sparks.add(new SparkNode(center.add(0, 0.55D, 0),
                        new Vec3(Math.cos(ang) * spd, vy, Math.sin(ang) * spd),
                        0.135F + rng.nextFloat() * 0.105F, 5.6F,
                        1.00F, 0.30F + rng.nextFloat() * 0.14F, 0.03F,
                        0.056F, 0.96F, 24 + rng.nextInt(18), true));
            }
            // 4. Swirling incandescent napalm embers & charred petroleum soot flakes rising in the thermal updraft.
            int ashCount = Math.max(12, Math.round(36 * scale));
            for (int i = 0; i < ashCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double rad = Math.sqrt(rng.nextDouble()) * outerR * 0.94D;
                ash.add(new AshFlake(center.add(Math.cos(ang) * rad, 0.5D + rng.nextDouble() * 4.5D, Math.sin(ang) * rad),
                        new Vec3(Math.cos(ang) * 0.04D, 0.14D + rng.nextDouble() * 0.16D, Math.sin(ang) * 0.04D),
                        0.14F + rng.nextFloat() * 0.14F, (i % 3 != 2) ? 0.95F : 0.0F,
                        rng.nextFloat() * 6.28F, 58 + rng.nextInt(40)));
            }
        }

        private void populateHeavyDemo(RandomSource rng, float scale) {
            boolean isUltimatum = (preset == BlastPreset.ULTIMATUM);
            if (isUltimatum) {
                // Classic compact mini-nuke: slender stem + wide mushroom cap (never a blind fog wall).
                int stem = Math.max(4, Math.round(8 * scale));
                for (int i = 0; i < stem; i++) {
                    float f = i / (float) Math.max(1, stem - 1);
                    smoke.add(new SmokePuff(center.add(0, 0.6D + f * 7.5D, 0),
                            new Vec3(0, 0.12D, 0),
                            innerR * 0.52F, innerR * 0.95F,
                            0.36F, 0.32F, 0.29F, 0.62F, 0.70F * (1.0F - f * 0.5F),
                            0.005F, 0.94F, 1 + i / 2, 54 + rng.nextInt(18)));
                }
                int cap = Math.max(8, Math.round(16 * scale));
                for (int i = 0; i < cap; i++) {
                    double ang = (Math.PI * 2.0D * i) / cap + rng.nextDouble() * 0.2D;
                    double rad = outerR * (0.22D + rng.nextDouble() * 0.26D);
                    smoke.add(new SmokePuff(center.add(Math.cos(ang) * rad, 8.0D + rng.nextDouble() * 2.0D, Math.sin(ang) * rad),
                            new Vec3(Math.cos(ang) * 0.12D, 0.05D, Math.sin(ang) * 0.12D),
                            1.8F, 3.8F, 0.42F, 0.38F, 0.35F, 0.56F, 0.40F,
                            0.003F, 0.93F, 4, 62 + rng.nextInt(24)));
                }
            } else {
                // EAT-411 (inner 10m / outer 25m): wide low-profile ground dust wall + embers across full radius.
                int wall = Math.max(12, Math.round(24 * scale));
                for (int i = 0; i < wall; i++) {
                    double ang = (Math.PI * 2.0D * i) / wall + rng.nextDouble() * 0.15D;
                    double dist = outerR * (0.32D + rng.nextDouble() * 0.58D);
                    smoke.add(new SmokePuff(center.add(Math.cos(ang) * dist, 0.7D + rng.nextDouble() * 1.4D, Math.sin(ang) * dist),
                            new Vec3(Math.cos(ang) * 0.28D, 0.04D + rng.nextDouble() * 0.04D, Math.sin(ang) * 0.28D),
                            2.2F, 4.4F, 0.45F, 0.40F, 0.35F, 0.44F, 0.22F,
                            0.002F, 0.90F, 2, 38 + rng.nextInt(18)));
                }
            }
            int sparkCount = Math.max(10, Math.round(28 * scale));
            for (int i = 0; i < sparkCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double spd = 0.38D + rng.nextDouble() * 0.78D;
                sparks.add(new SparkNode(center.add(0, 0.6D, 0),
                        new Vec3(Math.cos(ang) * spd, 0.42D + rng.nextDouble() * 0.68D, Math.sin(ang) * spd),
                        0.06F + rng.nextFloat() * 0.04F, 3.6F,
                        1.00F, 0.78F, 0.26F, 0.044F, 0.95F, 20 + rng.nextInt(14), true));
            }
            int ashCount = Math.max(8, Math.round(26 * scale));
            for (int i = 0; i < ashCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                double rad = Math.sqrt(rng.nextDouble()) * outerR * 0.85D;
                ash.add(new AshFlake(center.add(Math.cos(ang) * rad, 1.5D + rng.nextDouble() * 6.5D, Math.sin(ang) * rad),
                        new Vec3(Math.cos(ang) * 0.08D, 0.12D + rng.nextDouble() * 0.14D, Math.sin(ang) * 0.08D),
                        0.14F + rng.nextFloat() * 0.14F, (i % 3 == 0) ? 0.75F : 0.0F,
                        rng.nextFloat() * 6.28F, 52 + rng.nextInt(38)));
            }
        }

        private void populateShapedChargeAT(RandomSource rng, float scale) {
            // Shaped-Charge Anti-Tank (RPG-7 HEAT / GR-8 / AC-7 APHE):
            // High-velocity focused molten copper/metal spall sparks along the impact axis + crisp rebound fan!
            Vec3 jetAxis = heatJetAxis();
            Vec3 t1 = HD2VfxMesh.tangentOf(jetAxis);
            Vec3 t2 = jetAxis.cross(t1).normalize();
            int spallCount = Math.max(10, Math.round(24 * scale));
            for (int i = 0; i < spallCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 radTan = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                Vec3 dir;
                if (i < spallCount * 2 / 3) {
                    // Tight high-velocity spall cone spraying along the HEAT jet axis.
                    double spread = 0.14D + rng.nextDouble() * 0.36D;
                    dir = jetAxis.add(radTan.scale(spread)).normalize();
                } else {
                    // Violent back-splash metallic sparks off the armor plate.
                    dir = surfaceNormal.scale(0.55D + rng.nextDouble() * 0.55D).add(radTan.scale(0.85D)).normalize();
                }
                double spd = 0.52D + rng.nextDouble() * 0.72D;
                boolean hotWhite = (i % 3 == 0);
                sparks.add(new SparkNode(center.add(surfaceNormal.scale(0.08D)),
                        dir.scale(spd),
                        0.032F + rng.nextFloat() * 0.026F, 5.2F,
                        1.00F, hotWhite ? 0.94F : 0.72F, hotWhite ? 0.78F : 0.22F,
                        0.042F, 0.93F, 10 + rng.nextInt(9), true));
            }
            // Brief, clean grey-white propellant puff (clears fast so armor breach stays visible).
            int puffs = Math.max(3, Math.round(6 * scale));
            for (int i = 0; i < puffs; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 p = center.add(surfaceNormal.scale(0.25D)).add(Math.cos(ang) * innerR * 0.45D, 0.15D, Math.sin(ang) * innerR * 0.45D);
                smoke.add(new SmokePuff(p,
                        surfaceNormal.scale(0.08D).add(Math.cos(ang) * 0.08D, 0.04D, Math.sin(ang) * 0.08D),
                        innerR * 0.36F, innerR * 0.92F,
                        0.66F, 0.64F, 0.60F, 0.42F, 0.45F, 0.004F, 0.90F, 1, 16 + rng.nextInt(8)));
            }
        }

        private void populateGrenadeHe(RandomSource rng, float scale) {
            // Shared parametric HE grenade / launcher family (GL-21, M320, GP-31, AR-21 GL, Crossbow, Hand Grenades)
            boolean isFrag = (preset == BlastPreset.GRENADE_FRAG || preset == BlastPreset.CROSSBOW);
            int sparkCount = Math.max(8, Math.round((isFrag ? 22 : 16) * scale));
            for (int i = 0; i < sparkCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 t1 = HD2VfxMesh.tangentOf(surfaceNormal);
                Vec3 t2 = surfaceNormal.cross(t1).normalize();
                Vec3 rad = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                double spd = (0.30D + rng.nextDouble() * 0.48D) * Math.clamp(outerR / 6.5D, 0.65D, 1.35D);
                Vec3 vel = rad.scale(spd).add(surfaceNormal.scale(0.24D + rng.nextDouble() * 0.40D));
                sparks.add(new SparkNode(center.add(surfaceNormal.scale(0.12D)), vel,
                        isFrag ? 0.030F : 0.042F, isFrag ? 4.4F : 3.2F,
                        1.00F, 0.76F, 0.24F, 0.046F, 0.94F, 11 + rng.nextInt(8), true));
            }
            // Crisp compact gunsmoke clearing within 16-24 ticks so GL-21 rapid fire never blinds.
            int puffs = Math.max(4, Math.round(9 * scale));
            for (int i = 0; i < puffs; i++) {
                double ang = (Math.PI * 2.0D * i) / puffs + rng.nextDouble() * 0.35D;
                double dist = innerR * (0.25D + rng.nextDouble() * 0.55D);
                Vec3 t1 = HD2VfxMesh.tangentOf(surfaceNormal);
                Vec3 t2 = surfaceNormal.cross(t1).normalize();
                Vec3 off = t1.scale(Math.cos(ang) * dist).add(t2.scale(Math.sin(ang) * dist)).add(surfaceNormal.scale(0.25D));
                smoke.add(new SmokePuff(center.add(off),
                        off.normalize().scale(0.09D).add(0.0D, 0.05D, 0.0D),
                        innerR * 0.36F, innerR * 0.88F,
                        0.48F, 0.44F, 0.40F, 0.48F, 0.55F, 0.004F, 0.91F, 1, 16 + rng.nextInt(9)));
            }
        }

        private void populateAirburst(RandomSource rng, float scale) {
            boolean isRl77 = (preset == BlastPreset.RL77_BURST);
            // Spherical 3D shrapnel star streaks
            int rays = Math.max(10, Math.round((isRl77 ? 24 : 20) * scale));
            for (int i = 0; i < rays; i++) {
                double theta = rng.nextDouble() * Math.PI * 2.0D;
                double cosPhi = 2.0D * rng.nextDouble() - 1.0D;
                double sinPhi = Math.sqrt(Math.max(0.0D, 1.0D - cosPhi * cosPhi));
                Vec3 dir = new Vec3(sinPhi * Math.cos(theta), cosPhi, sinPhi * Math.sin(theta));
                double spd = (0.42D + rng.nextDouble() * 0.55D) * Math.clamp(outerR / 3.5D, 0.7D, 1.6D);
                sparks.add(new SparkNode(center, dir.scale(spd),
                        0.032F, 4.8F, 1.00F, 0.88F, 0.64F, 0.025F, 0.93F, 9 + rng.nextInt(6), true));
            }
            // Signature dark-grey flak clouds (no soil ring!)
            int puffs = Math.max(4, Math.round(7 * scale));
            for (int i = 0; i < puffs; i++) {
                Vec3 off = new Vec3(
                        (rng.nextDouble() - 0.5D) * outerR * 0.85D,
                        (rng.nextDouble() - 0.5D) * outerR * 0.65D,
                        (rng.nextDouble() - 0.5D) * outerR * 0.85D);
                smoke.add(new SmokePuff(center.add(off), off.scale(0.03D),
                        outerR * 0.24F, outerR * 0.52F,
                        0.28F, 0.28F, 0.30F, 0.56F, 0.15F, 0.002F, 0.92F, 1, 22 + rng.nextInt(10)));
            }
            if (isRl77) {
                for (int i = 0; i < 6; i++) {
                    double ang = (Math.PI * 2.0D * i) / 6.0D + rng.nextDouble() * 0.35D;
                    double rad = outerR * (0.48D + rng.nextDouble() * 0.36D);
                    Vec3 off = new Vec3(Math.cos(ang) * rad, (rng.nextDouble() - 0.3D) * outerR * 0.35D, Math.sin(ang) * rad);
                    subFlashes.add(new SubFlash(off, Math.max(0.75F, innerR * 0.42F), 1.0F + i * 0.35F, 4.0F));
                }
            }
        }

        private void populatePlasma(RandomSource rng, float scale) {
            // Dedicated Cobalt/Electric Blue Plasma family: SG-8P 离子喷, PLAS-45 纪元, PLAS-1 焦土, PLAS-101 净化者
            boolean isEpoch = (preset == BlastPreset.PLAS45);
            boolean isSg8p = (preset == BlastPreset.SG8P);
            // Crackling ionized cobalt-blue & electric-cyan plasma arcs/sparks (ZERO black gunpowder smoke!)
            int sparksN = Math.max(10, Math.round((isEpoch ? 34 : (isSg8p ? 26 : 18)) * scale));
            for (int i = 0; i < sparksN; i++) {
                double theta = rng.nextDouble() * Math.PI * 2.0D;
                double cosPhi = 2.0D * rng.nextDouble() - 1.0D;
                double sinPhi = Math.sqrt(Math.max(0.0D, 1.0D - cosPhi * cosPhi));
                Vec3 dir = new Vec3(sinPhi * Math.cos(theta), cosPhi, sinPhi * Math.sin(theta));
                double spd = (0.28D + rng.nextDouble() * 0.52D) * Math.clamp(outerR / 2.6D, 0.78D, 1.55D);
                boolean brightCyan = (i % 3 == 0);
                float cr = brightCyan ? 0.52F : (isEpoch ? 0.24F : 0.14F);
                float cg = brightCyan ? 0.90F : (isEpoch ? 0.48F : 0.56F);
                float cb = 1.00F;
                sparks.add(new SparkNode(center, dir.scale(spd),
                        (isEpoch ? 0.044F : 0.034F) + rng.nextFloat() * 0.018F, 4.8F,
                        cr, cg, cb, 0.008F, 0.90F, (isEpoch ? 12 : 9) + rng.nextInt(6), true));
            }
            // Brief translucent electric-blue ionized ozone wisps (keeps silhouette crisp & futuristic).
            int wisps = Math.max(3, Math.round((isEpoch ? 10 : (isSg8p ? 7 : 5)) * scale));
            for (int i = 0; i < wisps; i++) {
                double ang = (Math.PI * 2.0D * i) / wisps + rng.nextDouble() * 0.35D;
                double dist = innerR * (0.22D + rng.nextDouble() * 0.52D);
                Vec3 p = center.add(Math.cos(ang) * dist, 0.15D + rng.nextDouble() * 0.55D, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * 0.06D, 0.05D + rng.nextDouble() * 0.04D, Math.sin(ang) * 0.06D),
                        innerR * 0.34F, innerR * 0.85F,
                        isEpoch ? 0.24F : 0.14F, isEpoch ? 0.44F : 0.52F, 1.00F,
                        0.34F, 0.0F, 0.004F, 0.92F, 0, 14 + rng.nextInt(7)));
            }
        }

        private void populateLaserHeavy(RandomSource rng, float scale) {
            // LAS-99 Quasar Cannon: blinding golden-yellow solar laser explosion orb + incandescent gold spark shower!
            int sparksN = Math.max(14, Math.round(32 * scale));
            for (int i = 0; i < sparksN; i++) {
                double theta = rng.nextDouble() * Math.PI * 2.0D;
                double cosPhi = 2.0D * rng.nextDouble() - 1.0D;
                double sinPhi = Math.sqrt(Math.max(0.0D, 1.0D - cosPhi * cosPhi));
                Vec3 dir = new Vec3(sinPhi * Math.cos(theta), cosPhi, sinPhi * Math.sin(theta));
                double spd = (0.34D + rng.nextDouble() * 0.62D) * Math.clamp(outerR / 2.8D, 0.85D, 1.50D);
                boolean hotWhiteGold = (i % 3 == 0);
                sparks.add(new SparkNode(center, dir.scale(spd),
                        0.042F + rng.nextFloat() * 0.024F, 5.4F,
                        1.00F, hotWhiteGold ? 0.96F : 0.82F, hotWhiteGold ? 0.58F : 0.10F,
                        0.018F, 0.92F, 12 + rng.nextInt(8), true));
            }
            // Rising shimmering golden-white thermal vaporization vapor (NO black coal smoke).
            int wisps = Math.max(4, Math.round(9 * scale));
            for (int i = 0; i < wisps; i++) {
                double ang = (Math.PI * 2.0D * i) / wisps + rng.nextDouble() * 0.3D;
                double dist = innerR * (0.18D + rng.nextDouble() * 0.55D);
                Vec3 p = center.add(Math.cos(ang) * dist, 0.25D + i * 0.28D, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * 0.05D, 0.09D + rng.nextDouble() * 0.05D, Math.sin(ang) * 0.05D),
                        0.55F, 1.35F,
                        1.00F, 0.90F, 0.52F, 0.36F, 0.45F,
                        0.006F, 0.93F, 1, 20 + rng.nextInt(10)));
            }
        }

        private void populateCorrosive(RandomSource rng, float scale) {
            // S-11 Speargun: low swirling yellow-green corrosive mist expanding cleanly to outerRadius = 3m.
            int puffs = Math.max(6, Math.round(12 * scale));
            for (int i = 0; i < puffs; i++) {
                double ang = (Math.PI * 2.0D * i) / puffs + rng.nextDouble() * 0.3D;
                double dist = outerR * (0.20D + rng.nextDouble() * 0.62D);
                Vec3 p = center.add(Math.cos(ang) * dist, 0.25D + rng.nextDouble() * 0.45D, Math.sin(ang) * dist);
                smoke.add(new SmokePuff(p,
                        new Vec3(Math.cos(ang) * 0.06D, 0.025D + rng.nextDouble() * 0.02D, Math.sin(ang) * 0.06D),
                        outerR * 0.28F, outerR * 0.56F,
                        0.52F, 0.88F, 0.14F, 0.52F, 0.0F, 0.002F, 0.93F, 0, 26 + rng.nextInt(12)));
            }
        }

        /** Axis of the HEAT shaped-charge jet: along projectile entry, or rebounding cleanly off flat floor/wall. */
        Vec3 heatJetAxis() {
            if (wallHit) {
                // On hard block wall, show violent jet glancing + splash cone outward from wall.
                Vec3 refl = flightDir.subtract(surfaceNormal.scale(2.0D * flightDir.dot(surfaceNormal)));
                return refl.lengthSqr() > 1.0E-4D ? refl.normalize() : surfaceNormal;
            }
            if (flightDir.y < -0.55D && !airborne) {
                // Steep downward shot into ground: eject focused upward-angled molten spall cone.
                Vec3 refl = flightDir.subtract(surfaceNormal.scale(2.0D * flightDir.dot(surfaceNormal)));
                return refl.lengthSqr() > 1.0E-4D ? refl.normalize() : new Vec3(0.0D, 1.0D, 0.0D);
            }
            return flightDir;
        }

        boolean tick(ClientLevel level) {
            this.ageTicks++;
            Iterator<SparkNode> sit = sparks.iterator();
            while (sit.hasNext()) {
                if (!sit.next().tick(level)) sit.remove();
            }
            Iterator<SmokePuff> smit = smoke.iterator();
            while (smit.hasNext()) {
                if (!smit.next().tick()) smit.remove();
            }
            Iterator<AshFlake> ait = ash.iterator();
            while (ait.hasNext()) {
                if (!ait.next().tick()) ait.remove();
            }
            float maxCore = Math.max(Math.max(flashLife, coreLife), Math.max(waveLife, Math.max(jetLife, heatHazeLife)));
            return ageTicks <= maxCore + 2 || !sparks.isEmpty() || !smoke.isEmpty() || !ash.isEmpty();
        }
    }

    // ------------------------------------------------------------------ Payload Entry

    private static boolean markSeen(ClientLevel level, long eventId) {
        long now = level.getGameTime();
        var map = SEEN_BY_WORLD.computeIfAbsent(level.dimension(), k -> new LinkedHashMap<>());
        Iterator<Map.Entry<Long, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (now - e.getValue() > DEDUP_TTL_TICKS || map.size() > DEDUP_MAX) {
                it.remove();
            } else {
                break;
            }
        }
        if (map.containsKey(eventId)) return false;
        map.put(eventId, now);
        return true;
    }

    private static void play(BlastVfxPayload p) {
        if (!HD2WeaponParticles.HD2_BLAST_ENABLED) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) return;
        if (!markSeen(level, p.eventId())) return;

        BlastPreset preset = BlastPreset.byOrdinal(p.presetOrd());
        boolean wallHit = (p.flags() & BlastVfxPayload.FLAG_WALL_HIT) != 0;
        boolean airFlag = !wallHit && ((p.flags() & BlastVfxPayload.FLAG_AIRBURST) != 0 || preset.defaultAirburst);
        boolean entityHit = (p.flags() & BlastVfxPayload.FLAG_ENTITY_HIT) != 0;
        boolean waterFlag = (p.flags() & BlastVfxPayload.FLAG_UNDERWATER) != 0;

        Vec3 rawCenter = new Vec3(p.x(), p.y(), p.z());
        Vec3 flightDir = HD2VfxMesh.safeNormalize(new Vec3(p.dirX(), p.dirY(), p.dirZ()), new Vec3(0, -1, 0));
        Vec3 surfaceNormal = HD2VfxMesh.safeNormalize(new Vec3(p.normX(), p.normY(), p.normZ()), new Vec3(0, 1, 0));
        // Slight outward lift on wall/ground hits prevents Z-fighting while keeping exact damage alignment.
        Vec3 visualCenter = wallHit ? rawCenter.add(surfaceNormal.scale(0.18D)) : rawCenter;

        // Authoritative 1:1 server damage radii (never clamped or warped!).
        float outerR = Math.max(0.5F, p.outerRadius());
        float innerR = Math.clamp(p.innerRadius(), 0.25F, outerR);

        if (debugWireframe) {
            while (DEBUG_VOLUMES.size() >= MAX_DEBUG_RECORDS) {
                DEBUG_VOLUMES.pollFirst();
            }
            DEBUG_VOLUMES.addLast(new DebugVolume(rawCenter, innerR, outerR, flightDir, surfaceNormal));
        }

        // Non-orbital weapon camera shake (capped at 0.9° in ScreenShake, distance-squared falloff).
        double distSqr = mc.player.distanceToSqr(visualCenter.x, visualCenter.y, visualCenter.z);
        if (!preset.isOrbital()) {
            float wPower = preset.weaponShakePower();
            if (wPower > 0.0F && distSqr < 96.0D * 96.0D) {
                double falloff = 1.0D / (1.0D + distSqr / 400.0D);
                ScreenShake.trigger((float) (wPower * falloff));
            }
        }

        BlockPos bp = BlockPos.containing(rawCenter.x, rawCenter.y, rawCenter.z);
        boolean loaded = level.hasChunkAt(bp);
        Surface surface = waterFlag ? Surface.WATER
                : (loaded
                ? (wallHit ? detectWallSurface(level, bp, surfaceNormal) : detectSurface(level, bp, airFlag, entityHit))
                : (airFlag ? Surface.AIR : Surface.ROCK));

        float qualityScale = HD2VfxQuality.current().densityScale;
        float lodScale = distSqr <= 32.0D * 32.0D ? 1.0F : (distSqr <= 96.0D * 96.0D ? 0.65F : 0.38F);
        float density = qualityScale * lodScale;

        RandomSource rng = RandomSource.create(p.seed() == 0 ? p.eventId() : p.seed());
        while (ACTIVE.size() >= MAX_ACTIVE_BLASTS) {
            ACTIVE.pollFirst();
        }
        ACTIVE.addLast(new ActiveBlast(preset, visualCenter, rawCenter, innerR, outerR,
                flightDir, surfaceNormal, surface, wallHit, rng, density));

        // Client-only terrain block debris (never on airburst, water, plasma, heavy laser, corrosive, or entity hit).
        if (loaded && distSqr <= 96.0D * 96.0D
                && surface != Surface.AIR && surface != Surface.WATER && surface != Surface.BUG
                && preset.family != BlastPreset.Family.ENERGY_PLASMA
                && preset.family != BlastPreset.Family.LASER_HEAVY
                && preset.family != BlastPreset.Family.CORROSIVE_GAS) {
            BlockState state = wallHit ? findWallState(level, bp, surfaceNormal) : findGroundState(level, bp);
            if (state != null) {
                int count = Math.max(2, Math.round((preset.heavy ? 14 : 6) * density));
                for (int i = 0; i < count; i++) {
                    double ang = rng.nextDouble() * Math.PI * 2.0D;
                    double spd = (0.24D + rng.nextDouble() * 0.44D) * Math.min(2.0D, Math.sqrt(outerR) * 0.55D);
                    level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, state),
                            true, visualCenter.x, visualCenter.y + 0.15D, visualCenter.z,
                            Math.cos(ang) * spd, 0.28D + rng.nextDouble() * 0.45D, Math.sin(ang) * spd);
                }
            }
        }
    }

    // ------------------------------------------------------------------ Scene Detection

    private static Surface detectSurface(ClientLevel level, BlockPos at, boolean airFlag, boolean entityHit) {
        if (level.getFluidState(at).is(FluidTags.WATER)) return Surface.WATER;
        if (airFlag) {
            boolean nearSolid = false;
            for (int dy = 0; dy <= 1; dy++) {
                if (!level.getBlockState(at.below(dy)).isAir()) {
                    nearSolid = true;
                    break;
                }
            }
            if (!nearSolid) return Surface.AIR;
        }
        if (entityHit) return Surface.BUG;
        BlockState s = findGroundState(level, at);
        if (s == null) return Surface.AIR;
        return classifyBlock(level, at, s);
    }

    private static Surface detectWallSurface(ClientLevel level, BlockPos at, Vec3 n) {
        BlockState s = findWallState(level, at, n);
        return s == null ? Surface.ROCK : classifyBlock(level, at, s);
    }

    private static Surface classifyBlock(ClientLevel level, BlockPos at, BlockState s) {
        SoundType st = s.getSoundType(level, at, null);
        if (st == SoundType.METAL || st == SoundType.ANVIL || st == SoundType.NETHERITE_BLOCK || st == SoundType.COPPER) {
            return Surface.METAL;
        }
        if (s.is(BlockTags.SAND) || s.is(BlockTags.DIRT) || s.is(BlockTags.SNOW)) {
            return Surface.SAND_DIRT;
        }
        return Surface.ROCK;
    }

    private static BlockState findGroundState(ClientLevel level, BlockPos at) {
        for (int dy = 0; dy <= 2; dy++) {
            BlockPos q = at.below(dy);
            if (!level.hasChunkAt(q)) continue;
            BlockState s = level.getBlockState(q);
            if (!s.isAir() && s.getFluidState().isEmpty()) return s;
        }
        return null;
    }

    private static BlockState findWallState(ClientLevel level, BlockPos at, Vec3 n) {
        BlockPos behind = BlockPos.containing(
                at.getX() + 0.5D - n.x * 0.65D,
                at.getY() + 0.5D - n.y * 0.65D,
                at.getZ() + 0.5D - n.z * 0.65D);
        if (level.hasChunkAt(behind)) {
            BlockState s = level.getBlockState(behind);
            if (!s.isAir() && s.getFluidState().isEmpty()) return s;
        }
        return findGroundState(level, at);
    }

    // ------------------------------------------------------------------ Render Pipeline

    private static int noiseTextureId(Minecraft mc) {
        int id = mc.getTextureManager().getTexture(NOISE_TEX).getId();
        if (id != wrappedNoiseTexId) {
            int prev0 = RenderSystem.getShaderTexture(0);
            RenderSystem.setShaderTexture(0, id);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            RenderSystem.setShaderTexture(0, prev0);
            wrappedNoiseTexId = id;
        }
        return id;
    }

    private static void drawBatchVbo(ShaderInstance shader, VertexBuffer vbo, int noiseTexId) {
        int prev0 = RenderSystem.getShaderTexture(0);
        RenderSystem.setShaderTexture(0, noiseTexId);
        vbo.bind();
        vbo.drawWithShader(RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix(), shader);
        VertexBuffer.unbind();
        RenderSystem.setShaderTexture(0, prev0);
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        if (ACTIVE.isEmpty() && (!debugWireframe || DEBUG_VOLUMES.isEmpty())) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        Camera cam = event.getCamera();
        Vec3 camPos = cam.getPosition();
        Vec3 camRight = new Vec3(cam.getLeftVector()).scale(-1.0D);
        Vec3 camUp = new Vec3(cam.getUpVector());
        float pt = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        float timeSec = (Util.getMillis() % 1_000_000L) * 0.001F;
        ShaderInstance shader = shaderFailed ? null : blastShader;

        var mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        try {
            mvStack.mul(event.getModelViewMatrix());
            RenderSystem.applyModelViewMatrix();

            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.disableCull();
            RenderSystem.enableBlend();

            if (!ACTIVE.isEmpty()) {
                if (shader != null) {
                    // build each pass once on CPU, upload once to reusable GPU VBOs,
                    // and replay the emissive VBO in Selective Bloom with zero CPU rebuild.
                    int noiseTexId = noiseTextureId(mc);
                    ensureVbos();

                    boolean hasAlpha;
                    try (BlastMeshBatch alphaBatch = new BlastMeshBatch()) {
                        fillAlphaPass(alphaBatch, camPos, camRight, camUp, pt, timeSec);
                        hasAlpha = alphaBatch.uploadTo(vboAlpha);
                    }

                    boolean hasEmissive;
                    try (BlastMeshBatch emissiveBatch = new BlastMeshBatch()) {
                        fillEmissivePass(emissiveBatch, camPos, camRight, camUp, pt, timeSec);
                        hasEmissive = emissiveBatch.uploadTo(vboEmissive);
                    }

                    // Pass 1 (Alpha Blend): smoke, dark ash, cooling outer shells in original submission order.
                    RenderSystem.defaultBlendFunc();
                    if (hasAlpha) {
                        drawBatchVbo(shader, vboAlpha, noiseTexId);
                    }

                    // Pass 2 (Additive Blend + Unified Selective Bloom): 1 draw call main + 1 VBO replay in bloom.
                    RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                    if (hasEmissive) {
                        drawBatchVbo(shader, vboEmissive, noiseTexId);
                        HD2VfxPipeline.submitEmissive(
                                () -> drawBatchVbo(shader, vboEmissive, noiseTexId), 1.22F);
                    }

                    // Pass 3 (Unified Screen-Space Refraction & Heat Haze): Exact outerRadius pressure waves & core heat shimmer!
                    submitDistortionRequests(pt);
                } else {
                    RenderSystem.defaultBlendFunc();
                    RenderSystem.setShader(GameRenderer::getPositionColorShader);
                    drawShaderlessFallback(camPos, pt);
                }
            }

            // Pass 4 (Optional /hd2blastdebug): Crisp un-bloomed 3D server damage-radius wireframes.
            if (debugWireframe && !DEBUG_VOLUMES.isEmpty()) {
                renderDebugWireframes(event.getPoseStack(), camPos, mc.renderBuffers().bufferSource());
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static void fillAlphaPass(BlastMeshBatch batch, Vec3 camPos, Vec3 camRight, Vec3 camUp,
                                      float pt, float timeSec) {
        double cx = camPos.x, cy = camPos.y, cz = camPos.z;
        double rx = camRight.x, ry = camRight.y, rz = camRight.z;
        double ux = camUp.x, uy = camUp.y, uz = camUp.z;

        // Volumetric smoke puffs & corrosive mist (Mode 3)
        for (ActiveBlast b : ACTIVE) {
            if (b.smoke.isEmpty()) continue;
            float coreGlow = Math.max(0.0F, 1.0F - (b.ageTicks + pt) / Math.max(6.0F, b.coreLife * 1.1F));
            boolean noOrangeGlow = b.preset.family == BlastPreset.Family.CORROSIVE_GAS
                    || b.preset.family == BlastPreset.Family.ENERGY_PLASMA;
            float param = noOrangeGlow ? 0.0F : coreGlow * 0.75F;
            float intensity = noOrangeGlow ? 1.15F : 1.0F;
            batch.add(timeSec + b.seedPhase, intensity, param, 3.0F, buf -> {
                for (SmokePuff s : b.smoke) {
                    if (s.delayTicks > 0) continue;
                    float u = Math.clamp((s.age + pt) / (float) s.maxAge, 0.0F, 1.0F);
                    float fadeIn = Math.min(1.0F, u * 5.0F);
                    float fadeOut = 1.0F - u * u;
                    float alpha = s.peakAlpha * fadeIn * fadeOut;
                    if (alpha < 0.015F) continue;
                    float sz = s.startSize + (s.endSize - s.startSize) * (float) Math.sqrt(u);
                    double sx = s.px + (s.x - s.px) * pt - cx;
                    double sy = s.py + (s.y - s.py) * pt - cy;
                    double szp = s.pz + (s.z - s.pz) * pt - cz;
                    HD2VfxMesh.emitBillboard(buf, sx, sy, szp, rx, ry, rz, ux, uy, uz,
                            sz, s.r, s.g, s.b, alpha);
                }
            });
        }

        // Charred dark drifting ash flakes (Mode 5, param=0.52 = dark charred flakes)
        batch.add(timeSec, 1.0F, 0.52F, 5.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                for (AshFlake f : b.ash) {
                    if (f.emberGlow > 0.25F) continue;
                    float u = Math.clamp((f.age + pt) / (float) f.maxAge, 0.0F, 1.0F);
                    float alpha = Math.min(1.0F, u * 6.0F) * (1.0F - u) * 0.85F;
                    if (alpha < 0.02F) continue;
                    double fx = f.px + (f.x - f.px) * pt - cx;
                    double fy = f.py + (f.y - f.py) * pt - cy;
                    double fz = f.pz + (f.z - f.pz) * pt - cz;
                    HD2VfxMesh.emitBillboard(buf, fx, fy, fz, rx, ry, rz, ux, uy, uz,
                            f.size, 0.85F, 0.82F, 0.80F, alpha);
                }
            }
        });

        // Cooling outer fireball shells (Mode 0)
        int slices = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 10 : 14;
        int stacks = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 6 : 8;
        for (ActiveBlast b : ACTIVE) {
            if (b.surface == Surface.WATER
                    || b.preset.family == BlastPreset.Family.ENERGY_PLASMA
                    || b.preset.family == BlastPreset.Family.LASER_HEAVY
                    || b.preset.family == BlastPreset.Family.CORROSIVE_GAS
                    || b.preset.family == BlastPreset.Family.AIRBURST_FLAK) {
                continue;
            }
            float age = b.ageTicks + pt;
            if (age > b.coreLife) continue;
            float u = Math.clamp(age / b.coreLife, 0.0F, 1.0F);
            boolean is380 = (b.preset == BlastPreset.BARRAGE_380);
            boolean isNapalm = (b.preset.family == BlastPreset.Family.ORBITAL_NAPALM);
            float heat = isNapalm
                    ? (0.90F - 0.56F * u)
                    : (is380 ? (1.00F - 0.68F * u) : (1.0F - u) * (1.0F - 0.35F * u));
            float expand = (float) Math.pow(u, 0.38D);
            float rXZ = isNapalm
                    ? Math.min(b.outerR * 0.92F, b.innerR * (0.36F + 0.88F * expand))
                    : b.innerR * (0.30F + 0.70F * expand);
            float rY = isNapalm
                    ? rXZ * 0.42F
                    : (is380 ? rXZ * 1.72F
                            : (b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT ? rXZ * 0.78F : rXZ * 0.96F));
            float alpha = (1.0F - u * u) * (b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT ? 0.65F : (is380 ? 0.95F : 0.88F));
            if (alpha < 0.02F) continue;
            float minLat = b.airborne ? 0.0F : 0.42F;
            Vec3 rel = b.center.subtract(camPos);
            float tintR = 1.00F;
            float tintG = isNapalm ? 0.38F : (is380 ? 0.86F : 0.88F);
            float tintB = isNapalm ? 0.06F : (is380 ? 0.52F : 0.62F);

            batch.add(timeSec + b.seedPhase, is380 ? 1.48F : (isNapalm ? 1.32F : 1.25F), heat, 0.0F, buf -> {
                HD2VfxMesh.emitSphereShell(buf, rel, b.surfaceNormal, rXZ, rY, slices, stacks, minLat,
                        b.seedPhase + age * 0.18F, is380 ? 0.22F : 0.14F, tintR, tintG, tintB, alpha);
                if (is380) {
                    float riseY = b.innerR * (0.55F + 1.55F * (float) Math.pow(u, 0.52D));
                    Vec3 capRel = rel.add(0.0D, riseY, 0.0D);
                    float capXZ = rXZ * (0.76F + 0.32F * expand);
                    float capY = rXZ * (0.72F + 0.24F * expand);
                    HD2VfxMesh.emitSphereShell(buf, capRel, b.surfaceNormal, capXZ, capY, slices, stacks, 0.0F,
                            b.seedPhase + 4.7F + age * 0.22F, 0.24F, 1.00F, 0.78F, 0.38F, alpha * 0.94F);
                    HD2VfxMesh.emitTaperedCone(buf, rel, new Vec3(0.0D, 1.0D, 0.0D),
                            rXZ * 0.52F, capXZ * 0.58F, riseY + capY * 0.35F, 12, 5,
                            1.00F, 0.68F, 0.26F, alpha * 0.82F);
                } else if (isNapalm && !b.airborne) {
                    int lobes = 5;
                    for (int i = 0; i < lobes; i++) {
                        double ang = b.seedPhase + (Math.PI * 2.0D * i) / lobes;
                        double dist = b.outerR * (0.34D + 0.44D * expand);
                        Vec3 lobeRel = rel.add(Math.cos(ang) * dist, 0.10D, Math.sin(ang) * dist);
                        float lXZ = b.innerR * (0.42F + 0.38F * expand);
                        float lY = lXZ * 0.46F;
                        HD2VfxMesh.emitSphereShell(buf, lobeRel, b.surfaceNormal, lXZ, lY,
                                Math.max(8, slices - 4), Math.max(5, stacks - 2), 0.42F,
                                b.seedPhase + i * 2.3F + age * 0.14F, 0.18F,
                                1.00F, 0.34F, 0.04F, alpha * 0.82F);
                    }
                }
            });
        }
    }

    private static void fillEmissivePass(BlastMeshBatch batch, Vec3 camPos, Vec3 camRight, Vec3 camUp,
                                         float pt, float timeSec) {
        double cx = camPos.x, cy = camPos.y, cz = camPos.z;
        double rx = camRight.x, ry = camRight.y, rz = camRight.z;
        double ux = camUp.x, uy = camUp.y, uz = camUp.z;
        int slices = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 10 : 14;
        int stacks = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 6 : 8;
        int ringSegs = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 18 : 28;

        // 1. Radial detonation core flash & RL-77 sub-flashes (Mode 6, param=0)
        batch.add(timeSec, 1.75F, 0.0F, 6.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                if (b.surface == Surface.WATER) continue;
                float age = b.ageTicks + pt;
                if (age <= b.flashLife) {
                    float u = Math.clamp(age / b.flashLife, 0.0F, 1.0F);
                    boolean is380 = (b.preset == BlastPreset.BARRAGE_380);
                    boolean isNapalm = (b.preset.family == BlastPreset.Family.ORBITAL_NAPALM);
                    float alpha = (1.0F - u * u) * (isNapalm ? 0.78F : 1.0F);
                    float sz = is380
                            ? b.innerR * (0.95F + 0.85F * u)
                            : b.innerR * (0.65F + 0.55F * u);
                    float[] rgb = coreTint(b.preset);
                    Vec3 flashPos = b.center.add(b.surfaceNormal.scale(is380 ? b.innerR * 0.42D : 0.18D)).subtract(camPos);
                    HD2VfxMesh.emitBillboard(buf, flashPos, camRight, camUp, sz, rgb[0], rgb[1], rgb[2], alpha);
                }
                for (SubFlash sf : b.subFlashes) {
                    float sAge = age - sf.startTick;
                    if (sAge >= 0.0F && sAge <= sf.lifeTicks) {
                        float su = sAge / sf.lifeTicks;
                        HD2VfxMesh.emitBillboard(buf, b.center.add(sf.offset).subtract(camPos),
                                camRight, camUp, sf.radius * (0.55F + 0.65F * su),
                                1.00F, 0.84F, 0.48F, 1.0F - su * su);
                    }
                }
            }
        });

        // 2. Underwater pressure cavitation bubbles (Mode 6, param=1)
        batch.add(timeSec, 1.35F, 1.0F, 6.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                if (b.surface != Surface.WATER) continue;
                float age = b.ageTicks + pt;
                if (age > b.waveLife) continue;
                float u = Math.clamp(age / b.waveLife, 0.0F, 1.0F);
                float r = b.innerR + (b.outerR - b.innerR) * (float) Math.pow(u, 0.55D);
                HD2VfxMesh.emitBillboard(buf, b.center.subtract(camPos), camRight, camUp,
                        r, 0.72F, 0.96F, 1.00F, (1.0F - u * u) * 0.88F);
            }
        });

        // 3. Hot inner blackbody incandescent core (Mode 0, high heat, strictly inside innerRadius)
        for (ActiveBlast b : ACTIVE) {
            if (b.surface == Surface.WATER
                    || b.preset.family == BlastPreset.Family.ENERGY_PLASMA
                    || b.preset.family == BlastPreset.Family.LASER_HEAVY
                    || b.preset.family == BlastPreset.Family.CORROSIVE_GAS) {
                continue;
            }
            boolean is380 = (b.preset == BlastPreset.BARRAGE_380);
            boolean isNapalm = (b.preset.family == BlastPreset.Family.ORBITAL_NAPALM);
            float age = b.ageTicks + pt;
            float hotLife = b.coreLife * (is380 ? 0.72F : (isNapalm ? 0.75F : 0.58F));
            if (age > hotLife) continue;
            float u = Math.clamp(age / hotLife, 0.0F, 1.0F);
            float r = b.innerR * (0.28F + (is380 ? 0.68F : 0.58F) * (float) Math.pow(u, 0.45D));
            float rY = is380 ? r * 1.82F : (isNapalm ? r * 0.46F : r * 0.85F);
            float alpha = (1.0F - u * u) * (is380 ? 0.96F : 0.85F);
            Vec3 rel = b.center.subtract(camPos);
            float cr = 1.00F;
            float cg = isNapalm ? 0.42F : 0.94F;
            float cb = isNapalm ? 0.06F : 0.74F;
            batch.add(timeSec + b.seedPhase, is380 ? 1.92F : (isNapalm ? 1.55F : 1.65F),
                    isNapalm ? (0.78F - 0.32F * u) : (0.98F - 0.35F * u), 0.0F, buf -> {
                HD2VfxMesh.emitSphereShell(buf, rel, b.surfaceNormal, r, rY,
                        Math.max(8, slices - 2), Math.max(5, stacks - 2), b.airborne ? 0.0F : 0.42F,
                        b.seedPhase, is380 ? 0.16F : 0.10F, cr, cg, cb, alpha);
                if (is380) {
                    float riseY = b.innerR * (0.65F + 1.35F * (float) Math.pow(u, 0.55D));
                    HD2VfxMesh.emitSphereShell(buf, rel.add(0.0D, riseY, 0.0D), b.surfaceNormal,
                            r * 0.88F, r * 0.82F, Math.max(8, slices - 2), Math.max(5, stacks - 2), 0.0F,
                            b.seedPhase + 2.9F, 0.18F, 1.00F, 0.86F, 0.52F, alpha * 0.90F);
                }
            });
        }

        // 4. Exact outerRadius shockwave rings (Mode 1)
        batch.add(timeSec, 1.52F, 0.0F, 1.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                if (b.preset.family == BlastPreset.Family.CORROSIVE_GAS) continue;
                float age = b.ageTicks + pt;
                if (age > b.waveLife) continue;
                float u = Math.clamp(age / b.waveLife, 0.0F, 1.0F);
                boolean is380 = (b.preset == BlastPreset.BARRAGE_380);
                boolean isNapalm = (b.preset.family == BlastPreset.Family.ORBITAL_NAPALM);
                float leadR = b.innerR * 0.28F + (b.outerR - b.innerR * 0.28F) * (float) Math.pow(u, isNapalm ? 0.56D : 0.48D);
                float band = Math.max(0.32F, leadR * ((isNapalm ? 0.34F : 0.22F) + 0.14F * (1.0F - u)));
                float trailR = Math.max(0.05F, leadR - band);
                float alpha = (1.0F - u * u) * (is380 ? 0.98F : (b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT ? 0.96F : 0.88F));
                float[] rgb = shockTint(b.preset, b.surface == Surface.WATER);
                Vec3 rel = b.center.add(b.surfaceNormal.scale(b.airborne ? 0.0D : 0.10D)).subtract(camPos);

                if (b.airborne && (b.preset.family == BlastPreset.Family.AIRBURST_FLAK || b.preset == BlastPreset.SG8P)) {
                    HD2VfxMesh.emitRingBand(buf, rel, new Vec3(0, 1, 0), trailR, leadR, 0.0F, 0.0F, ringSegs, rgb[0], rgb[1], rgb[2], alpha * 0.78F);
                    HD2VfxMesh.emitRingBand(buf, rel, new Vec3(1, 0, 0), trailR, leadR, 0.0F, 0.0F, ringSegs, rgb[0], rgb[1], rgb[2], alpha * 0.62F);
                } else {
                    float innerLift = is380 ? 1.05F : (isNapalm ? 0.65F : (b.preset == BlastPreset.EAT411 ? 0.45F : 0.18F));
                    float outerLift = is380 ? 0.28F : (isNapalm ? 0.16F : (b.preset == BlastPreset.EAT411 ? 0.22F : 0.04F));
                    HD2VfxMesh.emitRingBand(buf, rel, b.surfaceNormal, trailR, leadR, innerLift, outerLift,
                            ringSegs, rgb[0], rgb[1], rgb[2], alpha);
                    if (is380) {
                        HD2VfxMesh.emitRingBand(buf, rel.add(0.0D, 0.35D, 0.0D), b.surfaceNormal,
                                Math.max(0.10F, leadR * 0.55F), leadR * 0.92F, 1.45F, 0.55F,
                                ringSegs, 1.00F, 0.92F, 0.68F, alpha * 0.72F);
                    } else if (b.preset.family == BlastPreset.Family.ENERGY_PLASMA
                            || b.preset.family == BlastPreset.Family.LASER_HEAVY) {
                        Vec3 tiltAxis = new Vec3(Math.cos(b.seedPhase) * 0.55D, 0.72D, Math.sin(b.seedPhase) * 0.55D).normalize();
                        HD2VfxMesh.emitRingBand(buf, rel.add(b.surfaceNormal.scale(b.innerR * 0.22D)), tiltAxis,
                                Math.max(0.05F, leadR * 0.68F), leadR * 0.98F, 0.0F, 0.0F,
                                ringSegs, rgb[0], rgb[1], rgb[2], alpha * 0.68F);
                    }
                }
            }
        });

        // 5. HEAT Shaped-Charge Jet Cone & Quasar Beam Axis (Mode 2)
        batch.add(timeSec, 1.85F, 0.0F, 2.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                if (b.jetLife <= 0.0F) continue;
                float age = b.ageTicks + pt;
                if (age > b.jetLife) continue;
                float u = Math.clamp(age / b.jetLife, 0.0F, 1.0F);
                float alpha = (1.0F - u * u);
                Vec3 rel = b.center.subtract(camPos);
                if (b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT) {
                    Vec3 axis = b.heatJetAxis();
                    float jetLen = b.outerR * (0.65F + 0.55F * (float) Math.pow(u, 0.35D));
                    float startR = b.innerR * (0.14F + 0.08F * u);
                    float endR = b.innerR * (0.48F + 0.26F * u);
                    HD2VfxMesh.emitTaperedCone(buf, rel, axis, startR, endR, jetLen, 12, 6,
                            1.00F, 0.68F, 0.20F, alpha * 0.88F);
                    HD2VfxMesh.emitTaperedCone(buf, rel, axis, startR * 0.45F, endR * 0.32F, jetLen * 1.08F, 10, 5,
                            0.88F, 0.96F, 1.00F, alpha);
                    if (!b.airborne) {
                        HD2VfxMesh.emitTaperedCone(buf, rel, b.surfaceNormal, startR * 0.8F, b.innerR * 0.65F, b.innerR * 0.85F, 10, 3,
                                1.00F, 0.82F, 0.42F, alpha * 0.58F);
                    }
                } else if (b.preset.family == BlastPreset.Family.LASER_HEAVY) {
                    Vec3 axis = b.flightDir.scale(-1.0D);
                    float len = b.outerR * (1.05F + 0.45F * u);
                    HD2VfxMesh.emitTaperedCone(buf, rel, axis, 0.22F, 0.72F, len, 12, 6,
                            1.00F, 0.80F, 0.10F, alpha * 0.92F);
                    HD2VfxMesh.emitTaperedCone(buf, rel, axis, 0.09F, 0.26F, len * 1.18F, 10, 5,
                            1.00F, 0.98F, 0.74F, alpha);
                }
            }
        });

        // 6. Cobalt-Blue Plasma Orbs (Mode 4 param=0.15) & Golden-Yellow Solar Laser Orbs (Mode 4 param=0.85)
        for (ActiveBlast b : ACTIVE) {
            if (b.surface == Surface.WATER) continue;
            boolean isPlasma = (b.preset.family == BlastPreset.Family.ENERGY_PLASMA);
            boolean isLaser = (b.preset.family == BlastPreset.Family.LASER_HEAVY);
            if (!isPlasma && !isLaser) continue;
            float age = b.ageTicks + pt;
            if (age > b.coreLife) continue;
            float u = Math.clamp(age / b.coreLife, 0.0F, 1.0F);
            Vec3 rel = b.center.subtract(camPos);

            if (isLaser) {
                float expand = (float) Math.pow(u, 0.36D);
                float rOuter = b.innerR * 0.42F + (b.outerR - b.innerR * 0.42F) * expand;
                float alpha = (1.0F - u * u) * 0.96F;
                Vec3 orbRel = b.airborne ? rel : rel.add(b.surfaceNormal.scale(b.innerR * 0.24D));
                batch.add(timeSec + b.seedPhase, 2.05F, 0.85F, 4.0F, buf -> {
                    HD2VfxMesh.emitSphereShell(buf, orbRel, b.surfaceNormal, rOuter, rOuter * 0.96F,
                            slices, stacks, 0.0F, b.seedPhase + age * 0.25F, 0.08F,
                            1.00F, 0.86F, 0.14F, alpha * 0.92F);
                    float rMid = b.innerR * (0.48F + 0.56F * (1.0F - u * 0.35F));
                    HD2VfxMesh.emitSphereShell(buf, orbRel, b.surfaceNormal, rMid, rMid * 0.95F,
                            Math.max(8, slices - 2), Math.max(5, stacks - 2), 0.0F,
                            b.seedPhase + 2.4F - age * 0.30F, 0.06F,
                            1.00F, 0.95F, 0.42F, alpha * 0.96F);
                    float rCore = b.innerR * (0.34F + 0.34F * (1.0F - u * 0.60F));
                    HD2VfxMesh.emitSphereShell(buf, orbRel, b.surfaceNormal, rCore, rCore,
                            Math.max(8, slices - 4), Math.max(5, stacks - 2), 0.0F,
                            b.seedPhase + 5.1F, 0.03F,
                            1.00F, 1.00F, 0.86F, alpha);
                });
            } else {
                boolean isEpoch = (b.preset == BlastPreset.PLAS45);
                boolean isSg8p = (b.preset == BlastPreset.SG8P);
                float expand = (float) Math.pow(u, 0.40D);
                float rOuter = b.innerR * 0.42F + (b.outerR - b.innerR * 0.42F) * expand;
                float rY = isSg8p ? rOuter * 0.86F : rOuter;
                float alpha = (1.0F - u * u) * 0.96F;
                float cr = isEpoch ? 0.24F : 0.12F;
                float cg = isEpoch ? 0.44F : 0.52F;
                float cb = 1.00F;
                batch.add(timeSec + b.seedPhase, isEpoch ? 2.05F : 1.90F, 0.15F, 4.0F, buf -> {
                    HD2VfxMesh.emitSphereShell(buf, rel, b.surfaceNormal, rOuter, rY,
                            slices, stacks, 0.0F, b.seedPhase + age * 0.24F, isEpoch ? 0.10F : 0.07F,
                            cr, cg, cb, alpha);
                    float rMid = b.innerR * (0.45F + 0.55F * (1.0F - u * 0.40F));
                    HD2VfxMesh.emitSphereShell(buf, rel, b.surfaceNormal, rMid, rMid * 0.94F,
                            Math.max(8, slices - 2), Math.max(5, stacks - 2), 0.0F,
                            b.seedPhase + 2.8F - age * 0.28F, 0.05F,
                            0.36F, 0.78F, 1.00F, alpha * 0.94F);
                    float rIn = b.innerR * (0.28F + 0.34F * (1.0F - u * 0.60F));
                    HD2VfxMesh.emitSphereShell(buf, rel, b.surfaceNormal, rIn, rIn * 0.92F,
                            Math.max(8, slices - 4), Math.max(5, stacks - 2), 0.0F,
                            b.seedPhase + 5.3F, 0.03F,
                            0.84F, 0.96F, 1.00F, alpha);
                });
            }
        }

        // 7. 3D Stretched Incandescent Sparks, HEAT Spall & Burning Napalm Gel Ribbons (Mode 5, param=0)
        batch.add(timeSec, 1.62F, 0.0F, 5.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                double maxLen = (b.preset.family == BlastPreset.Family.ORBITAL_NAPALM) ? 1.55D
                        : (b.preset == BlastPreset.BARRAGE_380 ? 1.25D : 0.90D);
                for (SparkNode s : b.sparks) {
                    if (!s.emissive) continue;
                    float u = Math.clamp((s.age + pt) / (float) s.maxAge, 0.0F, 1.0F);
                    float alpha = 1.0F - u * u;
                    if (alpha < 0.02F) continue;
                    double spd = Math.sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz);
                    float rad = s.radius * (1.0F - 0.30F * u);
                    float halfLen = Math.max(rad * 2.2F, (float) Math.min(maxLen, spd * s.stretch * 0.26D));
                    double sx = s.px + (s.x - s.px) * pt - cx;
                    double sy = s.py + (s.y - s.py) * pt - cy;
                    double sz = s.pz + (s.z - s.pz) * pt - cz;
                    HD2VfxMesh.emitSpindle(buf, sx, sy, sz, s.vx, s.vy, s.vz,
                            rad, halfLen, s.r, s.g, s.b, alpha);
                }
            }
        });

        // 8. Glowing 380mm / Napalm / Heavy Demo ember ash flakes (Mode 5, param=0.95)
        batch.add(timeSec, 1.45F, 0.95F, 5.0F, buf -> {
            for (ActiveBlast b : ACTIVE) {
                for (AshFlake f : b.ash) {
                    if (f.emberGlow <= 0.25F) continue;
                    float u = Math.clamp((f.age + pt) / (float) f.maxAge, 0.0F, 1.0F);
                    float alpha = Math.min(1.0F, u * 6.0F) * (1.0F - u) * f.emberGlow;
                    if (alpha < 0.02F) continue;
                    double fx = f.px + (f.x - f.px) * pt - cx;
                    double fy = f.py + (f.y - f.py) * pt - cy;
                    double fz = f.pz + (f.z - f.pz) * pt - cz;
                    HD2VfxMesh.emitBillboard(buf, fx, fy, fz, rx, ry, rz, ux, uy, uz,
                            f.size * 0.9F, 1.00F, 0.65F, 0.25F, alpha);
                }
            }
        });
    }

    private static void submitDistortionRequests(float pt) {
        for (ActiveBlast b : ACTIVE) {
            float age = b.ageTicks + pt;
            if (b.preset.family != BlastPreset.Family.CORROSIVE_GAS && age <= b.waveLife) {
                float u = Math.clamp(age / b.waveLife, 0.0F, 1.0F);
                float ringR = b.innerR * 0.30F + (b.outerR - b.innerR * 0.30F) * (float) Math.pow(u, 0.48D);
                float bandW = Math.max(0.45F, b.outerR * 0.14F);
                float fade = (1.0F - u) * (1.0F - u * 0.35F);

                float refractBase = switch (b.preset.family) {
                    case ORBITAL_HEAVY -> b.preset == BlastPreset.BARRAGE_380 ? 0.044F : 0.032F;
                    case HEAVY_DEMOLITION -> 0.032F;
                    case LASER_HEAVY -> 0.030F;      // intense Quasar solar laser detonation refraction
                    case SHAPED_CHARGE_AT -> 0.026F; // crisp high-pressure HEAT pulse
                    case ENERGY_PLASMA -> b.preset == BlastPreset.PLAS45 ? 0.026F : 0.022F;
                    case ORBITAL_NAPALM -> 0.018F;
                    default -> 0.014F;
                };
                float chromaBase = (b.preset.heavy || b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT
                        || b.preset.family == BlastPreset.Family.ENERGY_PLASMA
                        || b.preset.family == BlastPreset.Family.LASER_HEAVY) ? 0.0072F : 0.0028F;
                float rimGlow = b.preset == BlastPreset.BARRAGE_380 ? 0.72F
                        : (b.preset.family == BlastPreset.Family.LASER_HEAVY ? 0.68F
                        : (b.preset.family == BlastPreset.Family.ENERGY_PLASMA ? 0.58F
                        : ((b.preset.heavy || b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT) ? 0.55F : 0.32F)));
                float[] rgb = shockTint(b.preset, b.surface == Surface.WATER);
                HD2VfxPipeline.submitShockwave(b.center, ringR, bandW,
                        refractBase * fade, chromaBase * fade, rimGlow * fade,
                        rgb[0], rgb[1], rgb[2],
                        b.preset.heavy || b.preset.family == BlastPreset.Family.SHAPED_CHARGE_AT
                                || b.preset.family == BlastPreset.Family.LASER_HEAVY);
            }

            if (b.heatHazeLife > 0.0F && age <= b.heatHazeLife) {
                float hu = Math.clamp(age / b.heatHazeLife, 0.0F, 1.0F);
                boolean isNapalm = (b.preset.family == BlastPreset.Family.ORBITAL_NAPALM);
                boolean is380 = (b.preset == BlastPreset.BARRAGE_380);
                float strength = (1.0F - hu) * (isNapalm ? 1.15F : (is380 ? 1.05F : (b.preset.heavy ? 0.85F : 0.55F)));
                double yLift = is380 ? b.innerR * 0.65D : (isNapalm ? 1.2D : b.innerR * 0.35D);
                float hazeR = isNapalm ? Math.max(2.0F, b.outerR * 0.92F)
                        : (is380 ? Math.max(2.0F, b.innerR * 1.48F) : Math.max(1.2F, b.innerR * 1.15F));
                HD2VfxPipeline.submitHeatHaze(b.center.add(0.0D, yLift, 0.0D),
                        hazeR, strength, b.preset.heavy);
            }
        }
    }

    private static float[] coreTint(BlastPreset p) {
        return switch (p.family) {
            case ENERGY_PLASMA -> p == BlastPreset.PLAS45
                    ? new float[]{0.32F, 0.56F, 1.00F}
                    : new float[]{0.18F, 0.64F, 1.00F};
            case LASER_HEAVY -> new float[]{1.00F, 0.92F, 0.24F};
            case CORROSIVE_GAS -> new float[]{0.74F, 1.00F, 0.28F};
            case ORBITAL_NAPALM -> new float[]{1.00F, 0.42F, 0.08F};
            case SHAPED_CHARGE_AT -> new float[]{1.00F, 0.92F, 0.62F};
            default -> new float[]{1.00F, 0.88F, 0.52F};
        };
    }

    private static float[] shockTint(BlastPreset p, boolean underwater) {
        if (underwater) return new float[]{0.62F, 0.94F, 1.00F};
        return switch (p.family) {
            case ENERGY_PLASMA -> p == BlastPreset.PLAS45
                    ? new float[]{0.26F, 0.48F, 1.00F}
                    : new float[]{0.16F, 0.62F, 1.00F};
            case LASER_HEAVY -> new float[]{1.00F, 0.86F, 0.14F};
            case ORBITAL_NAPALM -> new float[]{1.00F, 0.34F, 0.06F};
            case SHAPED_CHARGE_AT -> new float[]{1.00F, 0.86F, 0.52F};
            case AIRBURST_FLAK -> new float[]{1.00F, 0.92F, 0.76F};
            default -> new float[]{1.00F, 0.78F, 0.36F};
        };
    }

    private static void drawShaderlessFallback(Vec3 camPos, float pt) {
        BufferBuilder buf = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (ActiveBlast b : ACTIVE) {
            float age = b.ageTicks + pt;
            if (age > b.waveLife) continue;
            float u = age / b.waveLife;
            float r = b.innerR + (b.outerR - b.innerR) * u;
            float a = (1.0F - u) * 0.6F;
            Vec3 c = b.center.subtract(camPos);
            int segs = 12;
            for (int i = 0; i < segs; i++) {
                double a0 = (Math.PI * 2.0D * i) / segs;
                double a1 = (Math.PI * 2.0D * (i + 1)) / segs;
                buf.addVertex((float) c.x, (float) (c.y + 0.15D), (float) c.z).setColor(1.0F, 0.75F, 0.25F, a);
                buf.addVertex((float) (c.x + Math.cos(a0) * r), (float) (c.y + 0.15D), (float) (c.z + Math.sin(a0) * r)).setColor(1.0F, 0.5F, 0.1F, a * 0.2F);
                buf.addVertex((float) (c.x + Math.cos(a1) * r), (float) (c.y + 0.15D), (float) (c.z + Math.sin(a1) * r)).setColor(1.0F, 0.5F, 0.1F, a * 0.2F);
            }
        }
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    private static void renderDebugWireframes(PoseStack poseStack, Vec3 camPos, MultiBufferSource.BufferSource buffers) {
        VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = poseStack.last().pose();

        for (DebugVolume v : DEBUG_VOLUMES) {
            float fade = Math.clamp(1.0F - (v.age / (float) DEBUG_TTL_TICKS) * 0.45F, 0.35F, 1.0F);
            // Red sphere = authoritative server innerRadius (100% damage + full AP).
            HD2VfxMesh.drawWireSphere(vc, mat, v.center, v.innerR, 20, 1.00F, 0.16F, 0.16F, fade);
            // Yellow sphere = authoritative server outerRadius (damage falls off linearly to 0).
            HD2VfxMesh.drawWireSphere(vc, mat, v.center, v.outerR, 28, 1.00F, 0.92F, 0.14F, fade * 0.90F);
            // Magenta arrow = projectile flight/impact axis (for verifying RPG-7 / GR-8 HEAT jet direction).
            HD2VfxMesh.drawWireLine(vc, mat, v.center, v.center.add(v.flightDir.scale(Math.min(4.0D, v.outerR))),
                    1.00F, 0.22F, 1.00F, fade);
            // Cyan arrow = surface outward normal (for verifying ground/wall shockwave orientation).
            HD2VfxMesh.drawWireLine(vc, mat, v.center, v.center.add(v.surfaceNormal.scale(Math.min(3.0D, v.innerR + 1.0D))),
                    0.18F, 0.96F, 1.00F, fade);
        }

        poseStack.popPose();
        buffers.endBatch(RenderType.lines());
    }
}
