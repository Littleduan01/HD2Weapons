package com.myhd2.hd2weapons.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.myhd2.hd2core.client.vfx.HD2VfxMesh;
import com.myhd2.hd2core.client.vfx.HD2VfxPipeline;
import com.myhd2.hd2core.client.vfx.HD2VfxQuality;
import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.combat.EnergyWeaponKind;
import com.myhd2.hd2weapons.combat.EnergyWeaponVfxPayload;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Custom GLSL client VFX renderer for dedicated Cobalt-Blue Plasma weapons (SG-8P, PLAS-45,
 * PLAS-1, PLAS-101) and Golden-Yellow Laser weapons (LAS-99 Quasar, LAS-5 Scythe, LAS-98 Laser
 * Cannon, LAS-16 Sickle, LAS-13 Trident, LAS-58 Talon), integrated into {@link HD2VfxPipeline}.
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = HD2Weapons.MOD_ID, value = Dist.CLIENT)
public final class EnergyWeaponVfxClient {

    private static final int MAX_TRANSIENT_BEAMS = 128;
    private static final int MAX_IMPACT_FLARES = 128;
    private static final int MAX_CONTINUOUS_BEAMS = 32;

    private static final Map<Long, ContinuousBeam> CONTINUOUS = new HashMap<>();
    private static final Deque<TransientBeam> BEAMS = new ArrayDeque<>();
    private static final Deque<ImpactFlare> FLARES = new ArrayDeque<>();
    /** Tracks active client-side TaCZ bullet IDs (no strong Entity references) to avoid per-frame full-world entity scans. */
    private static final Set<Integer> LIVE_BULLET_IDS = new HashSet<>();

    private static ShaderInstance energyShader;
    private static boolean shaderFailed;

    private EnergyWeaponVfxClient() {
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        EnergyWeaponVfxPayload.clientHandler = EnergyWeaponVfxClient::accept;
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        energyShader = null;
        shaderFailed = false;
        try {
            event.registerShader(new ShaderInstance(
                    event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "energy_vfx"),
                    DefaultVertexFormat.POSITION_TEX_COLOR), shader -> energyShader = shader);
        } catch (IOException | RuntimeException ex) {
            shaderFailed = true;
            HD2Weapons.logger().warn("[HD2Weapons] energy_vfx shader failed to load; using fallback", ex);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        clearAll();
    }

    @SubscribeEvent
    public static void onWorldUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel) {
            clearAll();
        }
    }

    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() && event.getEntity() instanceof EntityKineticBullet bullet) {
            LIVE_BULLET_IDS.add(bullet.getId());
        }
    }

    @SubscribeEvent
    public static void onEntityLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() && event.getEntity() instanceof EntityKineticBullet bullet) {
            LIVE_BULLET_IDS.remove(bullet.getId());
        }
    }

    private static void clearAll() {
        CONTINUOUS.clear();
        BEAMS.clear();
        FLARES.clear();
        LIVE_BULLET_IDS.clear();
    }

    // ------------------------------------------------------------------ Data Models

    private static final class ContinuousBeam {
        final EnergyWeaponKind kind;
        final int shooterId;
        Vec3 prevStart;
        Vec3 start;
        Vec3 prevHit;
        Vec3 hit;
        Vec3 normal;
        int idleTicks;
        int sparkThrottle;

        ContinuousBeam(EnergyWeaponKind kind, int shooterId, Vec3 start, Vec3 hit, Vec3 normal) {
            this.kind = kind;
            this.shooterId = shooterId;
            this.prevStart = start;
            this.start = start;
            this.prevHit = hit;
            this.hit = hit;
            this.normal = normal;
        }

        void refresh(Vec3 start, Vec3 hit, Vec3 normal) {
            this.prevStart = this.start;
            this.start = start;
            this.prevHit = this.hit;
            this.hit = hit;
            this.normal = normal;
            this.idleTicks = 0;
        }

        boolean tick() {
            this.prevStart = this.start;
            this.prevHit = this.hit;
            if (this.sparkThrottle > 0) this.sparkThrottle--;
            this.idleTicks++;
            return this.idleTicks <= 3;
        }
    }

    private static final class TransientBeam {
        final EnergyWeaponKind kind;
        final int shooterId;
        final Vec3 start;
        final Vec3 hit;
        final float width;
        final float maxLife;
        int ageTicks;

        TransientBeam(EnergyWeaponKind kind, int shooterId, Vec3 start, Vec3 hit, float width, float maxLife) {
            this.kind = kind;
            this.shooterId = shooterId;
            this.start = start;
            this.hit = hit;
            this.width = width;
            this.maxLife = maxLife;
        }

        boolean tick() {
            return ++this.ageTicks <= this.maxLife;
        }
    }

    private static final class EnergySpark {
        Vec3 prevPos;
        Vec3 pos;
        Vec3 vel;
        final float radius;
        final float stretch;
        final float r, g, b;
        final float gravity;
        int age;
        final int maxAge;
        boolean bounced;

        EnergySpark(Vec3 pos, Vec3 vel, float radius, float stretch,
                    float r, float g, float b, float gravity, int maxAge) {
            this.prevPos = pos;
            this.pos = pos;
            this.vel = vel;
            this.radius = radius;
            this.stretch = stretch;
            this.r = r;
            this.g = g;
            this.b = b;
            this.gravity = gravity;
            this.maxAge = maxAge;
        }

        boolean tick(ClientLevel level) {
            this.prevPos = this.pos;
            if (++this.age > this.maxAge) return false;
            Vec3 nv = new Vec3(this.vel.x * 0.91D, (this.vel.y - gravity) * 0.91D, this.vel.z * 0.91D);
            Vec3 np = this.pos.add(nv);
            BlockPos bp = BlockPos.containing(np.x, np.y, np.z);
            if (level.hasChunkAt(bp) && !level.getBlockState(bp).getCollisionShape(level, bp).isEmpty()) {
                if (this.bounced) return false;
                this.bounced = true;
                BlockPos prevBp = BlockPos.containing(this.pos.x, this.pos.y, this.pos.z);
                this.vel = new Vec3(
                        bp.getX() != prevBp.getX() ? -nv.x * 0.40D : nv.x * 0.62D,
                        bp.getY() != prevBp.getY() ? -nv.y * 0.35D : nv.y * 0.62D,
                        bp.getZ() != prevBp.getZ() ? -nv.z * 0.40D : nv.z * 0.62D);
                this.pos = this.pos.add(this.vel.scale(0.30D));
            } else {
                this.vel = nv;
                this.pos = np;
            }
            return true;
        }

        Vec3 lerped(float pt) {
            return new Vec3(
                    prevPos.x + (pos.x - prevPos.x) * pt,
                    prevPos.y + (pos.y - prevPos.y) * pt,
                    prevPos.z + (pos.z - prevPos.z) * pt);
        }
    }

    private static final class VaporWisp {
        Vec3 prevPos;
        Vec3 pos;
        Vec3 vel;
        final float startSize;
        final float endSize;
        int age;
        final int maxAge;

        VaporWisp(Vec3 pos, Vec3 vel, float startSize, float endSize, int maxAge) {
            this.prevPos = pos;
            this.pos = pos;
            this.vel = vel;
            this.startSize = startSize;
            this.endSize = endSize;
            this.maxAge = maxAge;
        }

        boolean tick() {
            this.prevPos = this.pos;
            if (++this.age > this.maxAge) return false;
            this.vel = new Vec3(this.vel.x * 0.92D, this.vel.y * 0.92D + 0.004D, this.vel.z * 0.92D);
            this.pos = this.pos.add(this.vel);
            return true;
        }

        Vec3 lerped(float pt) {
            return new Vec3(
                    prevPos.x + (pos.x - prevPos.x) * pt,
                    prevPos.y + (pos.y - prevPos.y) * pt,
                    prevPos.z + (pos.z - prevPos.z) * pt);
        }
    }

    private static final class ImpactFlare {
        final EnergyWeaponKind kind;
        final Vec3 pos;
        final Vec3 normal;
        final float size;
        final float flashLife;
        final List<EnergySpark> sparks;
        final List<VaporWisp> wisps;
        int ageTicks;

        ImpactFlare(EnergyWeaponKind kind, Vec3 pos, Vec3 normal, boolean blockHit, RandomSource rng, float qScale) {
            this.kind = kind;
            this.pos = pos;
            this.normal = normal;
            boolean isCannon = (kind == EnergyWeaponKind.LASER_CANNON);
            boolean isQuasar = (kind == EnergyWeaponKind.LASER_QUASAR);
            boolean isEpoch = (kind == EnergyWeaponKind.PLAS_EPOCH);
            this.size = isQuasar ? 0.95F : (isCannon ? 0.56F : (isEpoch ? 0.52F : (kind.isLaser() ? 0.34F : 0.38F)));
            this.flashLife = isQuasar ? 7.5F : (isCannon ? 4.5F : (kind.isLaser() ? 3.5F : 4.2F));

            Vec3 t1 = HD2VfxMesh.tangentOf(normal);
            Vec3 t2 = normal.cross(t1).normalize();
            Vec3 origin = pos.add(normal.scale(0.05D));

            int sparkBase = isQuasar ? 12 : (isCannon ? 7 : (kind == EnergyWeaponKind.LASER_TALON ? 6 : 4));
            int sparkCount = Math.max(2, Math.round(sparkBase * qScale));
            this.sparks = new ArrayList<>(sparkCount);
            for (int i = 0; i < sparkCount; i++) {
                double ang = rng.nextDouble() * Math.PI * 2.0D;
                Vec3 tan = t1.scale(Math.cos(ang)).add(t2.scale(Math.sin(ang)));
                Vec3 dir = normal.scale(0.45D + rng.nextDouble() * 0.65D)
                        .add(tan.scale(0.45D + rng.nextDouble() * 0.85D)).normalize();
                double spd = (0.18D + rng.nextDouble() * 0.34D) * (isCannon || isQuasar ? 1.35D : 1.0D);
                float sr, sg, sb;
                if (kind.isLaser()) {
                    boolean hot = (i % 3 == 0);
                    sr = 1.00F;
                    sg = hot ? 0.96F : 0.84F;
                    sb = hot ? 0.56F : 0.12F;
                } else {
                    boolean hot = (i % 3 == 0);
                    sr = hot ? 0.54F : kind.r;
                    sg = hot ? 0.90F : kind.g;
                    sb = 1.00F;
                }
                this.sparks.add(new EnergySpark(origin, dir.scale(spd),
                        (isCannon || isQuasar ? 0.026F : 0.018F) + rng.nextFloat() * 0.012F,
                        3.8F, sr, sg, sb, kind.isLaser() ? 0.030F : 0.014F,
                        6 + rng.nextInt(5)));
            }

            // Subtle non-bloomed laser burn smoke wisp on block / heavy laser impact.
            if (kind.isLaser() && (blockHit || isCannon || isQuasar)) {
                int wCount = Math.max(1, Math.round((isCannon ? 2 : 1) * qScale));
                this.wisps = new ArrayList<>(wCount);
                for (int i = 0; i < wCount; i++) {
                    Vec3 vel = normal.scale(0.03D).add(
                            (rng.nextDouble() - 0.5D) * 0.025D,
                            0.035D + rng.nextDouble() * 0.03D,
                            (rng.nextDouble() - 0.5D) * 0.025D);
                    this.wisps.add(new VaporWisp(origin, vel,
                            isCannon ? 0.20F : 0.12F, isCannon ? 0.52F : 0.34F,
                            11 + rng.nextInt(7)));
                }
            } else {
                this.wisps = List.of();
            }
        }

        boolean tick(ClientLevel level) {
            this.ageTicks++;
            Iterator<EnergySpark> sit = sparks.iterator();
            while (sit.hasNext()) {
                if (!sit.next().tick(level)) sit.remove();
            }
            Iterator<VaporWisp> wit = wisps.iterator();
            while (wit.hasNext()) {
                if (!wit.next().tick()) wit.remove();
            }
            return this.ageTicks <= this.flashLife || !sparks.isEmpty() || !wisps.isEmpty();
        }
    }

    // ------------------------------------------------------------------ Payload Entry & Tick

    public static void accept(EnergyWeaponVfxPayload p) {
        if (p == null) return;
        EnergyWeaponKind kind = EnergyWeaponKind.byOrdinal(p.kindOrd());
        if (kind == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        Vec3 start = new Vec3(p.startX(), p.startY(), p.startZ());
        Vec3 hit = new Vec3(p.hitX(), p.hitY(), p.hitZ());
        Vec3 normal = HD2VfxMesh.safeNormalize(new Vec3(p.normX(), p.normY(), p.normZ()), new Vec3(0.0D, 1.0D, 0.0D));
        float qScale = HD2VfxQuality.current().densityScale;
        RandomSource rng = RandomSource.create(p.seed() == 0 ? Float.floatToIntBits(p.hitX()) : p.seed());

        if (kind.isContinuousBeam()) {
            long key = (((long) p.shooterId()) << 8) | (kind.ordinal() & 0xFFL);
            ContinuousBeam beam = CONTINUOUS.get(key);
            if (beam == null) {
                if (CONTINUOUS.size() >= MAX_CONTINUOUS_BEAMS) {
                    CONTINUOUS.clear();
                }
                beam = new ContinuousBeam(kind, p.shooterId(), start, hit, normal);
                CONTINUOUS.put(key, beam);
            } else {
                beam.refresh(start, hit, normal);
            }
            // Spawn sizzling burn sparks at a steady cadence (every 2 ticks) so 20Hz beams stay smooth & light.
            if (beam.sparkThrottle <= 0) {
                beam.sparkThrottle = 2;
                addFlare(new ImpactFlare(kind, hit, normal, p.blockHit(), rng, qScale));
            }
            return;
        }

        // Pulsed lasers (LAS-16, LAS-13, LAS-58), Quasar full-length golden lance (LAS-99),
        // and plasma shot wakes (PLAS-1, PLAS-101, PLAS-45, SG-8P).
        float beamLife = switch (kind) {
            case LASER_QUASAR -> 9.5F;
            case LASER_TALON -> 5.5F;
            case LASER_SICKLE, LASER_TRIDENT -> 3.8F;
            case PLAS_EPOCH -> 4.5F;
            default -> 3.2F;
        };
        while (BEAMS.size() >= MAX_TRANSIENT_BEAMS) {
            BEAMS.pollFirst();
        }
        BEAMS.addLast(new TransientBeam(kind, p.shooterId(), start, hit, kind.beamRadius, beamLife));
        addFlare(new ImpactFlare(kind, hit, normal, p.blockHit(), rng, qScale));
    }

    private static void addFlare(ImpactFlare flare) {
        while (FLARES.size() >= MAX_IMPACT_FLARES) {
            FLARES.pollFirst();
        }
        FLARES.addLast(flare);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            if (!CONTINUOUS.isEmpty() || !BEAMS.isEmpty() || !FLARES.isEmpty()) clearAll();
            return;
        }
        Iterator<Map.Entry<Long, ContinuousBeam>> cit = CONTINUOUS.entrySet().iterator();
        while (cit.hasNext()) {
            if (!cit.next().getValue().tick()) cit.remove();
        }
        Iterator<TransientBeam> bit = BEAMS.iterator();
        while (bit.hasNext()) {
            if (!bit.next().tick()) bit.remove();
        }
        Iterator<ImpactFlare> fit = FLARES.iterator();
        while (fit.hasNext()) {
            if (!fit.next().tick(level)) fit.remove();
        }
    }

    // ------------------------------------------------------------------ Render Pipeline

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;

        // Collect live in-flight plasma & Quasar bullets (transient local list, NEVER retained across frames).
        List<InFlightOrb> liveOrbs = collectLiveOrbs(level, event.getPartialTick().getGameTimeDeltaPartialTick(true));
        if (CONTINUOUS.isEmpty() && BEAMS.isEmpty() && FLARES.isEmpty() && liveOrbs.isEmpty()) {
            return;
        }

        Camera cam = event.getCamera();
        Vec3 camPos = cam.getPosition();
        Vec3 camRight = new Vec3(cam.getLeftVector()).scale(-1.0D);
        Vec3 camUp = new Vec3(cam.getUpVector());
        Vec3 camForward = new Vec3(cam.getLookVector());
        float pt = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        float timeSec = (Util.getMillis() % 1_000_000L) * 0.001F;
        ShaderInstance shader = shaderFailed ? null : energyShader;
        boolean lowQuality = HD2VfxQuality.current() == HD2VfxQuality.LOW;

        var mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        try {
            mvStack.mul(event.getModelViewMatrix());
            RenderSystem.applyModelViewMatrix();

            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.disableCull();
            RenderSystem.enableBlend();

            if (shader != null) {
                // Pass 1 (Alpha Blend, Non-Bloomed): Subtle laser thermal vaporization wisps.
                RenderSystem.defaultBlendFunc();
                drawMode(shader, timeSec, 1.0F, 4.0F, 0.0F, buf -> {
                    for (ImpactFlare f : FLARES) {
                        for (VaporWisp w : f.wisps) {
                            float u = Math.clamp((w.age + pt) / (float) w.maxAge, 0.0F, 1.0F);
                            float alpha = Math.min(1.0F, u * 5.0F) * (1.0F - u * u) * 0.48F;
                            if (alpha < 0.02F) continue;
                            float sz = w.startSize + (w.endSize - w.startSize) * (float) Math.sqrt(u);
                            HD2VfxMesh.emitBillboard(buf, w.lerped(pt).subtract(camPos), camRight, camUp,
                                    sz, 0.90F, 0.88F, 0.82F, alpha);
                        }
                    }
                });

                // Pass 2 (Additive Emissive + Unified HD2Core Selective Bloom):
                // Golden-yellow laser beams, cobalt-blue plasma orbs & trails, thermal impact flares, sparks!
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                Runnable emissivePass = () -> drawEmissiveEnergy(
                        shader, mc, level, liveOrbs, camPos, camForward, camRight, camUp, pt, timeSec);
                emissivePass.run();
                if (!lowQuality) {
                    HD2VfxPipeline.submitEmissive(emissivePass, 1.18F);
                    submitLaserHeatHaze(pt);
                }
            } else {
                RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                drawFallback(mc, level, camPos, camForward, camRight, camUp, pt);
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private record InFlightOrb(EnergyWeaponKind kind, Vec3 pos, Vec3 velDir, double speed) {
    }

    private static List<InFlightOrb> collectLiveOrbs(ClientLevel level, float pt) {
        if (LIVE_BULLET_IDS.isEmpty()) {
            return List.of();
        }
        List<InFlightOrb> list = List.of();
        Iterator<Integer> it = LIVE_BULLET_IDS.iterator();
        while (it.hasNext()) {
            Entity e = level.getEntity(it.next());
            if (!(e instanceof EntityKineticBullet bullet) || !bullet.isAlive()) {
                it.remove();
                continue;
            }
            EnergyWeaponKind kind = EnergyWeaponKind.forId(bullet.getGunId());
            if (kind == null || (!kind.inFlightOrb && kind.category != EnergyWeaponKind.Category.LASER_PULSE)) {
                continue;
            }
            Vec3 pos = bullet.getPosition(pt);
            Vec3 dm = bullet.getDeltaMovement();
            double spd = dm.length();
            Vec3 dir = spd > 1.0E-4D ? dm.scale(1.0D / spd) : bullet.getLookAngle();
            if (list.isEmpty()) list = new ArrayList<>(8);
            list.add(new InFlightOrb(kind, pos, dir, spd));
        }
        return list;
    }

    private static void drawEmissiveEnergy(ShaderInstance shader, Minecraft mc, ClientLevel level,
                                           List<InFlightOrb> liveOrbs,
                                           Vec3 camPos, Vec3 camForward, Vec3 camRight, Vec3 camUp,
                                           float pt, float timeSec) {
        int slices = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 8 : 12;
        int stacks = HD2VfxQuality.current() == HD2VfxQuality.LOW ? 5 : 7;

        // 1A. Golden-Yellow Laser Beams (Continuous LAS-5/LAS-98 + Pulsed LAS-16/LAS-13/LAS-58 + Quasar Lance)
        drawMode(shader, timeSec, 1.95F, 0.0F, 1.0F, buf -> {
            for (ContinuousBeam b : CONTINUOUS.values()) {
                float fade = Math.clamp(1.0F - (b.idleTicks + pt - 1.0F) / 2.5F, 0.0F, 1.0F);
                if (fade < 0.03F) continue;
                Vec3 start = resolveMuzzle(mc, level, b.shooterId, lerp(b.prevStart, b.start, pt),
                        camPos, camForward, camRight, camUp, pt);
                Vec3 hit = lerp(b.prevHit, b.hit, pt);
                float pulse = 0.92F + 0.08F * (float) Math.sin(timeSec * 42.0F);
                emitBeamRibbon(buf, start, hit, camPos, b.kind.beamRadius * pulse, b.kind.r, b.kind.g, b.kind.b, fade);
                // Wider golden outer heat sheath around the beam.
                emitBeamRibbon(buf, start, hit, camPos, b.kind.beamRadius * 2.15F,
                        1.00F, b.kind == EnergyWeaponKind.LASER_CANNON ? 0.68F : 0.82F, 0.06F, fade * 0.42F);
            }
            for (TransientBeam b : BEAMS) {
                if (!b.kind.isLaser()) continue;
                float u = Math.clamp((b.ageTicks + pt) / b.maxLife, 0.0F, 1.0F);
                float alpha = (1.0F - u * u);
                if (alpha < 0.02F) continue;
                Vec3 start = resolveMuzzle(mc, level, b.shooterId, b.start, camPos, camForward, camRight, camUp, pt);
                float w = b.width * (1.15F - 0.50F * u);
                emitBeamRibbon(buf, start, b.hit, camPos, w, b.kind.r, b.kind.g, b.kind.b, alpha);
                if (b.kind == EnergyWeaponKind.LASER_QUASAR) {
                    emitBeamRibbon(buf, start, b.hit, camPos, w * 2.4F, 1.00F, 0.72F, 0.06F, alpha * 0.48F);
                }
            }
            // In-flight golden laser bolt wakes (Quasar & visible pulse laser bolts)
            for (InFlightOrb orb : liveOrbs) {
                if (!orb.kind.isLaser()) continue;
                double tailLen = orb.kind == EnergyWeaponKind.LASER_QUASAR
                        ? Math.max(4.5D, orb.speed * 0.55D)
                        : Math.max(1.8D, Math.min(6.5D, orb.speed * 0.45D));
                Vec3 tail = orb.pos.subtract(orb.velDir.scale(tailLen));
                emitBeamRibbon(buf, tail, orb.pos, camPos,
                        orb.kind == EnergyWeaponKind.LASER_QUASAR ? 0.22F : orb.kind.beamRadius * 1.4F,
                        orb.kind.r, orb.kind.g, orb.kind.b, 0.96F);
            }
        });

        // 1B. Cobalt-Blue Plasma Trails & Shot Wakes (SG-8P, PLAS-45, PLAS-1, PLAS-101)
        drawMode(shader, timeSec, 1.85F, 0.0F, 0.0F, buf -> {
            for (TransientBeam b : BEAMS) {
                if (b.kind.isLaser()) continue;
                float u = Math.clamp((b.ageTicks + pt) / b.maxLife, 0.0F, 1.0F);
                float alpha = (1.0F - u * u) * 0.85F;
                if (alpha < 0.02F) continue;
                Vec3 start = resolveMuzzle(mc, level, b.shooterId, b.start, camPos, camForward, camRight, camUp, pt);
                float w = b.width * (1.10F - 0.55F * u);
                emitBeamRibbon(buf, start, b.hit, camPos, w, b.kind.r, b.kind.g, b.kind.b, alpha);
            }
            for (InFlightOrb orb : liveOrbs) {
                if (orb.kind.isLaser()) continue;
                double tailLen = Math.max(1.6D, Math.min(5.5D, orb.speed * 0.72D));
                Vec3 tail = orb.pos.subtract(orb.velDir.scale(tailLen));
                emitBeamRibbon(buf, tail, orb.pos, camPos, orb.kind.orbRadius * 0.95F,
                        orb.kind.r, orb.kind.g, orb.kind.b, 0.92F);
            }
        });

        // 2. Live In-Flight 3D Energy Orbs (Cobalt-Blue Plasma Balls & Golden-Yellow Quasar Solar Orb)
        if (!liveOrbs.isEmpty()) {
            drawMode(shader, timeSec, 2.05F, 1.0F, 0.15F, buf -> {
                for (InFlightOrb orb : liveOrbs) {
                    if (orb.kind.isLaser() || !orb.kind.inFlightOrb) continue;
                    Vec3 rel = orb.pos.subtract(camPos);
                    float r = orb.kind.orbRadius;
                    HD2VfxMesh.emitSphereShell(buf, rel, orb.velDir, r, r * 1.15F,
                            slices, stacks, 0.0F, timeSec * 4.0F, 0.10F,
                            orb.kind.r, orb.kind.g, orb.kind.b, 0.95F);
                    HD2VfxMesh.emitSphereShell(buf, rel, orb.velDir, r * 0.55F, r * 0.62F,
                            Math.max(6, slices - 4), Math.max(4, stacks - 2), 0.0F, timeSec * 6.0F, 0.04F,
                            0.84F, 0.96F, 1.00F, 1.00F);
                }
            });
            drawMode(shader, timeSec, 2.15F, 1.0F, 0.85F, buf -> {
                for (InFlightOrb orb : liveOrbs) {
                    if (!orb.kind.isLaser() || !orb.kind.inFlightOrb) continue;
                    Vec3 rel = orb.pos.subtract(camPos);
                    float r = orb.kind.orbRadius;
                    HD2VfxMesh.emitSphereShell(buf, rel, orb.velDir, r, r * 1.25F,
                            slices, stacks, 0.0F, timeSec * 5.0F, 0.10F,
                            1.00F, 0.86F, 0.14F, 0.96F);
                    HD2VfxMesh.emitSphereShell(buf, rel, orb.velDir, r * 0.58F, r * 0.65F,
                            Math.max(6, slices - 4), Math.max(4, stacks - 2), 0.0F, timeSec * 7.0F, 0.04F,
                            1.00F, 1.00F, 0.86F, 1.00F);
                }
            });
        }

        // 3. Impact Thermal Laser Cut Flares (Golden-Yellow) & Blue Plasma Scorch Flares (Cobalt-Blue)
        drawMode(shader, timeSec, 1.90F, 2.0F, 1.0F, buf -> {
            for (ContinuousBeam b : CONTINUOUS.values()) {
                float fade = Math.clamp(1.0F - (b.idleTicks + pt - 1.0F) / 2.5F, 0.0F, 1.0F);
                if (fade < 0.03F) continue;
                Vec3 hitPos = lerp(b.prevHit, b.hit, pt).add(b.normal.scale(0.05D)).subtract(camPos);
                float sz = (b.kind == EnergyWeaponKind.LASER_CANNON ? 0.68F : 0.36F)
                        * (0.90F + 0.15F * (float) Math.sin(timeSec * 36.0F));
                HD2VfxMesh.emitBillboard(buf, hitPos, camRight, camUp, sz, b.kind.r, b.kind.g, b.kind.b, fade);
                Vec3 t1 = HD2VfxMesh.tangentOf(b.normal);
                Vec3 t2 = b.normal.cross(t1).normalize();
                HD2VfxMesh.emitBillboard(buf, hitPos, t1, t2, sz * 0.95F,
                        1.00F, 0.78F, 0.12F, fade * 0.78F);
            }
            for (ImpactFlare f : FLARES) {
                if (!f.kind.isLaser()) continue;
                float age = f.ageTicks + pt;
                if (age > f.flashLife) continue;
                float u = Math.clamp(age / f.flashLife, 0.0F, 1.0F);
                float alpha = (1.0F - u * u);
                float sz = f.size * (0.55F + 0.65F * u);
                Vec3 rel = f.pos.add(f.normal.scale(0.05D)).subtract(camPos);
                HD2VfxMesh.emitBillboard(buf, rel, camRight, camUp, sz, f.kind.r, f.kind.g, f.kind.b, alpha);
            }
        });
        drawMode(shader, timeSec, 1.85F, 2.0F, 0.0F, buf -> {
            for (ImpactFlare f : FLARES) {
                if (f.kind.isLaser()) continue;
                float age = f.ageTicks + pt;
                if (age > f.flashLife) continue;
                float u = Math.clamp(age / f.flashLife, 0.0F, 1.0F);
                float alpha = (1.0F - u * u);
                float sz = f.size * (0.60F + 0.70F * u);
                Vec3 rel = f.pos.add(f.normal.scale(0.05D)).subtract(camPos);
                HD2VfxMesh.emitBillboard(buf, rel, camRight, camUp, sz, f.kind.r, f.kind.g, f.kind.b, alpha);
            }
        });

        // 4. 3D Stretched Energy Sparks (Golden-Yellow Laser Sparks & Cobalt-Blue Plasma Sparks)
        drawMode(shader, timeSec, 1.72F, 3.0F, 1.0F, buf -> {
            for (ImpactFlare f : FLARES) {
                if (!f.kind.isLaser()) continue;
                emitSparkList(buf, f.sparks, camPos, pt);
            }
        });
        drawMode(shader, timeSec, 1.72F, 3.0F, 0.0F, buf -> {
            for (ImpactFlare f : FLARES) {
                if (f.kind.isLaser()) continue;
                emitSparkList(buf, f.sparks, camPos, pt);
            }
        });
    }

    private static void emitSparkList(BufferBuilder buf, List<EnergySpark> list, Vec3 camPos, float pt) {
        for (EnergySpark s : list) {
            float u = Math.clamp((s.age + pt) / (float) s.maxAge, 0.0F, 1.0F);
            float alpha = 1.0F - u * u;
            if (alpha < 0.02F) continue;
            double spd = s.vel.length();
            float rad = s.radius * (1.0F - 0.30F * u);
            float halfLen = Math.max(rad * 2.2F, (float) Math.min(0.65D, spd * s.stretch * 0.24D));
            HD2VfxMesh.emitSpindle(buf, s.lerped(pt).subtract(camPos), s.vel, rad, halfLen, s.r, s.g, s.b, alpha);
        }
    }

    private static void submitLaserHeatHaze(float pt) {
        for (ContinuousBeam b : CONTINUOUS.values()) {
            if (b.kind != EnergyWeaponKind.LASER_CANNON) continue;
            float fade = Math.clamp(1.0F - (b.idleTicks + pt - 1.0F) / 2.5F, 0.0F, 1.0F);
            if (fade > 0.1F) {
                HD2VfxPipeline.submitHeatHaze(lerp(b.prevHit, b.hit, pt), 1.35F, fade * 0.65F, false);
            }
        }
    }

    private static Vec3 resolveMuzzle(Minecraft mc, ClientLevel level, int shooterId, Vec3 fallback,
                                      Vec3 camPos, Vec3 camForward, Vec3 camRight, Vec3 camUp, float pt) {
        if (shooterId < 0) return fallback;
        if (mc.player != null && mc.player.getId() == shooterId && mc.options.getCameraType().isFirstPerson()) {
            return camPos.add(camForward.scale(0.72D)).add(camRight.scale(0.22D)).subtract(camUp.scale(0.16D));
        }
        Entity shooter = level.getEntity(shooterId);
        if (shooter != null && shooter.isAlive()) {
            Vec3 eye = shooter.getEyePosition(pt);
            Vec3 look = shooter.getViewVector(pt);
            Vec3 right = look.cross(new Vec3(0.0D, 1.0D, 0.0D));
            right = right.lengthSqr() > 1.0E-5D ? right.normalize() : new Vec3(1.0D, 0.0D, 0.0D);
            return eye.add(look.scale(0.65D)).add(right.scale(0.26D)).add(0.0D, -0.14D, 0.0D);
        }
        return fallback;
    }

    /** Camera-aligned volumetric ribbon from start -> end so beams stay crisp from every angle. */
    private static void emitBeamRibbon(BufferBuilder buf, Vec3 start, Vec3 end, Vec3 camPos,
                                       float halfWidth, float r, float g, float b, float alpha) {
        Vec3 diff = end.subtract(start);
        double lenSqr = diff.lengthSqr();
        if (lenSqr < 1.0E-5D) return;
        Vec3 dir = diff.scale(1.0D / Math.sqrt(lenSqr));
        Vec3 mid = start.add(end).scale(0.5D);
        Vec3 toCam = camPos.subtract(mid);
        Vec3 side = dir.cross(toCam);
        if (side.lengthSqr() < 1.0E-6D) {
            side = HD2VfxMesh.tangentOf(dir);
        } else {
            side = side.normalize();
        }
        Vec3 w = side.scale(halfWidth);
        Vec3 sRel = start.subtract(camPos);
        Vec3 eRel = end.subtract(camPos);

        Vec3 p0 = sRel.subtract(w);
        Vec3 p1 = sRel.add(w);
        Vec3 p2 = eRel.add(w);
        Vec3 p3 = eRel.subtract(w);
        buf.addVertex((float) p0.x, (float) p0.y, (float) p0.z).setUv(0.0F, 0.0F).setColor(r, g, b, alpha);
        buf.addVertex((float) p1.x, (float) p1.y, (float) p1.z).setUv(1.0F, 0.0F).setColor(r, g, b, alpha);
        buf.addVertex((float) p2.x, (float) p2.y, (float) p2.z).setUv(1.0F, 1.0F).setColor(r, g, b, alpha);
        buf.addVertex((float) p0.x, (float) p0.y, (float) p0.z).setUv(0.0F, 0.0F).setColor(r, g, b, alpha);
        buf.addVertex((float) p2.x, (float) p2.y, (float) p2.z).setUv(1.0F, 1.0F).setColor(r, g, b, alpha);
        buf.addVertex((float) p3.x, (float) p3.y, (float) p3.z).setUv(0.0F, 1.0F).setColor(r, g, b, alpha);
    }

    private interface Emitter {
        void emit(BufferBuilder buf);
    }

    private static void drawMode(ShaderInstance shader, float timeSec, float intensity,
                                 float mode, float param, Emitter emitter) {
        RenderSystem.setShader(() -> shader);
        shader.safeGetUniform("EnergyParams").set(timeSec, intensity, mode, param);
        BufferBuilder buf = Tesselator.getInstance().begin(
                VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_TEX_COLOR);
        emitter.emit(buf);
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    private static void drawFallback(Minecraft mc, ClientLevel level, Vec3 camPos,
                                     Vec3 camForward, Vec3 camRight, Vec3 camUp, float pt) {
        BufferBuilder buf = Tesselator.getInstance().begin(
                VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (TransientBeam b : BEAMS) {
            float u = Math.clamp((b.ageTicks + pt) / b.maxLife, 0.0F, 1.0F);
            float alpha = 1.0F - u;
            Vec3 start = resolveMuzzle(mc, level, b.shooterId, b.start, camPos, camForward, camRight, camUp, pt);
            Vec3 diff = b.hit.subtract(start);
            if (diff.lengthSqr() < 1.0E-5D) continue;
            Vec3 side = diff.normalize().cross(camPos.subtract(start));
            side = side.lengthSqr() < 1.0E-6D ? camRight : side.normalize();
            Vec3 w = side.scale(b.width);
            Vec3 sRel = start.subtract(camPos);
            Vec3 eRel = b.hit.subtract(camPos);
            Vec3 p0 = sRel.subtract(w), p1 = sRel.add(w), p2 = eRel.add(w), p3 = eRel.subtract(w);
            buf.addVertex((float) p0.x, (float) p0.y, (float) p0.z).setColor(b.kind.r, b.kind.g, b.kind.b, alpha);
            buf.addVertex((float) p1.x, (float) p1.y, (float) p1.z).setColor(b.kind.r, b.kind.g, b.kind.b, alpha);
            buf.addVertex((float) p2.x, (float) p2.y, (float) p2.z).setColor(b.kind.r, b.kind.g, b.kind.b, alpha);
            buf.addVertex((float) p0.x, (float) p0.y, (float) p0.z).setColor(b.kind.r, b.kind.g, b.kind.b, alpha);
            buf.addVertex((float) p2.x, (float) p2.y, (float) p2.z).setColor(b.kind.r, b.kind.g, b.kind.b, alpha);
            buf.addVertex((float) p3.x, (float) p3.y, (float) p3.z).setColor(b.kind.r, b.kind.g, b.kind.b, alpha);
        }
        var built = buf.build();
        if (built != null) {
            BufferUploader.drawWithShader(built);
        }
    }

    private static Vec3 lerp(Vec3 a, Vec3 b, float t) {
        return new Vec3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t);
    }
}
