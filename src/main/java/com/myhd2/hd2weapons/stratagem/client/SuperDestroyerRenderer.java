package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * 超级驱逐舰的渲染器。
 * <p>
 * <b>朝向只绕 Y 轴。</b> 船永远水平（轨道上的船不会翻跟头），所以只用 yaw。
 * 网格长轴在 +Z，而 MC 实体的"前"也是 +Z，因此 {@code -yaw} 就是正确的映射
 * （MC 的 {@code yaw=0} 指 +Z，yaw 增大朝 -X，见 {@code Vec3.directionFromRotation}）。
 * <p>
 * <b>用世界光照，不全亮。</b> 船是实体布景，夜里它就该是暗的 —— 全亮会让它看起来像
 * 一张贴在天空上的贴纸。真正需要发光的是炮弹（见 {@link OrbitalShellRenderer}）。
 */
public class SuperDestroyerRenderer extends EntityRenderer<SuperDestroyerEntity> {

    /**
     * 舰体长度（格）。
     * <p>
     * 网格归一化后最长轴是 1.0，所以这个数就是实际长度。
     * 50 格在 120 格高空撑得住 —— 再小会像一架飞机，再大会在抬头时糊满整个屏幕。
     */
    private static final float LENGTH = 50.0F;

    private static final ResourceLocation FALLBACK_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/misc/white.png");

    public SuperDestroyerRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
    }

    @Override
    public void render(SuperDestroyerEntity entity, float entityYaw, float partialTick,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        MeshModel mesh = MeshModel.get("super_destroyer");
        if (mesh == null) {
            return;
        }
        pose.pushPose();
        float yRot = Mth.lerp(partialTick, entity.yRotO, entity.getYRot());
        pose.mulPose(Axis.YP.rotationDegrees(-yRot));
        MeshRenderer.render(pose, buffers, mesh, LENGTH, packedLight, OverlayTexture.NO_OVERLAY);
        pose.popPose();
        super.render(entity, entityYaw, partialTick, pose, buffers, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(SuperDestroyerEntity entity) {
        MeshModel mesh = MeshModel.get("super_destroyer");
        return mesh == null ? FALLBACK_TEXTURE : mesh.texture();
    }
}
