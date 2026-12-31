package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.myhd2.hd2weapons.stratagem.entity.OrbitalShellEntity;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * 轨道炮弹的渲染器。
 * <p>
 * <b>朝向直接套原版箭矢的约定。</b> 网格的长轴在 +X（HD2 原始网格就是这样），
 * 而原版箭矢也是沿 +X 建模的，所以这里能用那一套久经考验的变换：
 * 先绕 Y 转 {@code yaw - 90}，再绕 Z 转 {@code pitch}。
 * 朝向本身由服务端每 tick 写进 {@code xRot/yRot} 并同步，渲染器不需要自己算速度方向。
 * <p>
 * <b>全亮（FULL_BRIGHT）。</b> 一发从轨道打下来的 380mm 炮弹是自发光体 ——
 * 用世界光照会让它在夜里变成一块暗铁疙瘩。全亮同时也让它在 120 格外仍然显眼。
 */
public class OrbitalShellRenderer extends EntityRenderer<OrbitalShellEntity> {

    /** 炮弹长度（格）。网格已归一化到最长轴 1.0，所以这就是实际尺寸。 */
    private static final float LENGTH = 1.8F;

    private static final ResourceLocation FALLBACK_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/misc/white.png");

    public OrbitalShellRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
    }

    @Override
    public void render(OrbitalShellEntity entity, float entityYaw, float partialTick,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        MeshModel mesh = MeshModel.get("orbital_shell");
        if (mesh == null) {
            return;
        }
        pose.pushPose();
        float yRot = Mth.lerp(partialTick, entity.yRotO, entity.getYRot());
        float xRot = Mth.lerp(partialTick, entity.xRotO, entity.getXRot());
        pose.mulPose(Axis.YP.rotationDegrees(yRot - 90.0F));
        pose.mulPose(Axis.ZP.rotationDegrees(xRot));
        MeshRenderer.render(pose, buffers, mesh, LENGTH, LightTexture.FULL_BRIGHT,
                OverlayTexture.NO_OVERLAY);
        pose.popPose();
        super.render(entity, entityYaw, partialTick, pose, buffers, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(OrbitalShellEntity entity) {
        MeshModel mesh = MeshModel.get("orbital_shell");
        return mesh == null ? FALLBACK_TEXTURE : mesh.texture();
    }
}
