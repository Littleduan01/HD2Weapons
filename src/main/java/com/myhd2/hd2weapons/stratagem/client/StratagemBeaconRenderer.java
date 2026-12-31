package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.BeaconSignals;
import com.myhd2.hd2weapons.stratagem.entity.StratagemBeaconEntity;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * 战备信标的渲染器：**球 + 通天红色光柱**。
 * <p>
 * <b>球</b>：HD2 里没有专门的战备球模型（`equipment/` 下只有 attachment / backpacks /
 * melee / primary / sidearm / support / throwables），所以按"像手雷那样"的要求，
 * 直接提了一颗 HD2 自己的手雷（`impact_grenade`，1094 面）当球 —— 见
 * {@code tools/hd2_ship_shell_mesh.py --ball}。飞行中它会自转。
 * <p>
 * <b>光柱</b>：落地之后从信标往上打一根红色的通天光柱，用
 * {@code RenderType.entityTranslucentEmissive} —— 半透明 + 自发光，因此白天黑夜都亮，
 * 而且不会把身后的地形挡住。
 * <p>
 * 光柱是**客户端渲染**的，不是粒子也不是实体：一根 120 格高的柱子如果每 tick 发粒子，
 * 那是每 tick 几百个粒子的流量，而这里一个顶点缓冲就够了。
 */
public class StratagemBeaconRenderer extends EntityRenderer<StratagemBeaconEntity> {

    /** 球的直径（格）。战备球比手雷小一圈，但太小了在草地上看不见。 */
    static final ResourceLocation SUPPLY_TEXTURE=ResourceLocation.fromNamespaceAndPath(
            HD2Weapons.MOD_ID,"textures/entity/supply_signal.png");
    private static final float BALL_SIZE = 0.42F;

    /** 光柱宽度（格）。太粗就不像"一根激光线"了。 */
    private static final float BEAM_WIDTH = 0.34F;

    /** 光柱贴图每一段覆盖多少格高度。 */
    private static final float BEAM_SEGMENT = 12.0F;

    /** 光柱面数（绕 Y 均分）。4 面从任意角度看都是一根实心柱子。 */
    private static final int BEAM_FACES = 4;

    private static final ResourceLocation BEAM_TEXTURE = ResourceLocation.fromNamespaceAndPath(
            HD2Weapons.MOD_ID, "textures/entity/stratagem_beam.png");

    private static final ResourceLocation FALLBACK_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/misc/white.png");

    public StratagemBeaconRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.15F;
    }

    /** 增援与支援装备共用蓝色球和光柱；小队补给保留专用贴图和蓝色光柱。 */
    public static boolean isSupportWeapon(String id) {
        return BeaconSignals.isSupportWeapon(id);
    }

    public static boolean isBlueBall(String id) {
        return BeaconSignals.isBlueBall(id);
    }

    public static boolean isBlueBeam(String id) {
        return isBlueBall(id) || "hd2weapons:resupply".equals(id);
    }

    private static boolean isReinforcement(StratagemBeaconEntity entity) {
        return isBlueBall(entity.stratagemId());
    }

    /** 球体贴图染色乘数：原贴图是红色调的手雷，增援/支援武器球乘成蓝调。 */
    static final float[] BLUE_BALL_TINT = new float[] {0.35F, 0.85F, 1.6F, 1.0F};
    private static final float[] DEFAULT_BALL_TINT = new float[] {1.0F, 1.0F, 1.0F, 1.0F};

    private static float[] ballTint(StratagemBeaconEntity entity) {
        return isReinforcement(entity) ? BLUE_BALL_TINT : DEFAULT_BALL_TINT;
    }

    @Override
    public void render(StratagemBeaconEntity entity, float entityYaw, float partialTick,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        MeshModel mesh = MeshModel.get("stratagem_ball");
        if (mesh != null) {
            pose.pushPose();
            // 飞行中自转；落地之后停住（不然一颗在地上的球还在转，很怪）。
            if (!entity.isLanded()) {
                pose.mulPose(Axis.YP.rotationDegrees(
                        (entity.tickCount + partialTick) * 14.0F));
                pose.mulPose(Axis.XP.rotationDegrees(
                        (entity.tickCount + partialTick) * 9.0F));
            }
            // 自发光：它是带红灯的信标，夜里也该看得见。
            MeshRenderer.textured(pose, buffers, mesh, BALL_SIZE,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                    ballTint(entity), getTextureLocation(entity));
            pose.popPose();
        }

        if (entity.isLanded()) {
            renderBeam(entity, pose, buffers);
        }
        super.render(entity, entityYaw, partialTick, pose, buffers, packedLight);
    }

    /**
     * 从信标往上打一根光柱。
     * <p>
     * 打到 {@code getMaxBuildHeight()}（主世界 320）而不是"固定 120 格"——
     * 固定高度会在高山地形里从半空中断掉，而"通天"是这个效果的要点。
     */
    private void renderBeam(StratagemBeaconEntity entity, PoseStack pose,
                            MultiBufferSource buffers) {
        double bottom = entity.getY() + 0.15D;
        double top = entity.level().getMaxBuildHeight();
        float height = (float) (top - bottom);
        if (height <= 0.5F) {
            return;
        }
        // 落地之后随着打击临近而变亮 —— 越亮说明越接近命中。
        float urgency = 1.0F;
        int impact = entity.impactTicks();
        if (impact > 0) {
            float progress = Mth.clamp(entity.landedTicks() / (float) impact, 0.0F, 1.0F);
            urgency = 0.55F + 0.45F * progress;
        }
        float alpha = 0.85F * urgency;

        //  #6 / 增援、补给、支援武器光柱为蓝色，攻击战备保持红色。
        boolean blue = isBlueBeam(entity.stratagemId());
        float bottomR = blue ? 0.30F : 1.0F;
        float bottomG = blue ? 0.55F : 0.18F;
        float bottomB = blue ? 1.0F : 0.14F;
        float topR = blue ? 0.45F : 1.0F;
        float topG = blue ? 0.68F : 0.32F;
        float topB = blue ? 1.0F : 0.26F;

        VertexConsumer consumer = buffers.getBuffer(RenderType.entityTranslucentEmissive(
                BEAM_TEXTURE));
        float half = BEAM_WIDTH * 0.5F;
        float vRepeat = height / BEAM_SEGMENT;

        for (int face = 0; face < BEAM_FACES; face++) {
            pose.pushPose();
            pose.mulPose(Axis.YP.rotationDegrees(face * (180.0F / BEAM_FACES)));
            PoseStack.Pose last = pose.last();
            // 一个竖直四边形：左右各 half，从 bottom 到 top。
            // 顶点顺序要保证正面朝外（逆时针），否则会被背面剔除掉。
            consumer.addVertex(last, -half, 0.0F, 0.0F)
                    .setColor(bottomR, bottomG, bottomB, alpha)
                    .setUv(0.0F, vRepeat)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT)
                    .setNormal(last, 0.0F, 0.0F, -1.0F);
            consumer.addVertex(last, half, 0.0F, 0.0F)
                    .setColor(bottomR, bottomG, bottomB, alpha)
                    .setUv(1.0F, vRepeat)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT)
                    .setNormal(last, 0.0F, 0.0F, -1.0F);
            consumer.addVertex(last, half, height, 0.0F)
                    .setColor(topR, topG, topB, alpha * 0.35F)
                    .setUv(1.0F, 0.0F)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT)
                    .setNormal(last, 0.0F, 0.0F, -1.0F);
            consumer.addVertex(last, -half, height, 0.0F)
                    .setColor(topR, topG, topB, alpha * 0.35F)
                    .setUv(0.0F, 0.0F)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT)
                    .setNormal(last, 0.0F, 0.0F, -1.0F);
            pose.popPose();
        }
    }

    /**
     * **永远通过视锥剔除。**
     * <p>
     * <b>为什么必须覆盖这个。</b> 实测反馈："视角里没有球那个光柱就没了"。
     * 真因是 {@code EntityRenderer.shouldRender} 拿**实体的包围盒**去做视锥判断 ——
     * 而这个包围盒是那颗 0.25 格的球。玩家一抬头（球在画面外），
     * 整个渲染调用就被跳过，连带那根 120 格高的光柱一起消失。
     * <p>
     * <b>为什么直接返回 true 而不是"用光柱的包围盒去判"。</b>
     * 光柱是从落点一直打到世界高度上限的竖直线，它的包围盒几乎覆盖整个视野柱 ——
     * 与其每次构造一个巨大的 AABB 去做视锥测试，不如直接画。
     * 一个世界里同时存在的信标是个位数，代价可以忽略；距离由
     * {@code shouldRenderAtSqrDistance} 管。
     */
    @Override
    public boolean shouldRender(StratagemBeaconEntity entity, Frustum frustum,
                                double cameraX, double cameraY, double cameraZ) {
        return true;
    }

    @Override
    public ResourceLocation getTextureLocation(StratagemBeaconEntity entity) {
        if ("hd2weapons:resupply".equals(entity.stratagemId())) return SUPPLY_TEXTURE;
        MeshModel mesh = MeshModel.get("stratagem_ball");
        return mesh == null ? FALLBACK_TEXTURE : mesh.texture();
    }
}
