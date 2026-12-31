package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

/**
 * Renders a {@link MeshModel} via its static GPU {@link VertexBuffer} VBO,
 * eliminating per-frame CPU triangle submission across orbital shells, stratagem balls, and
 * ground Super Destroyers while preserving exact scale, tint, and world lighting.
 */
public final class MeshRenderer {

    private static final float[] DEFAULT_TINT = {1.0F, 1.0F, 1.0F, 1.0F};

    private MeshRenderer() {
    }

    public static void render(PoseStack pose, MultiBufferSource buffers, MeshModel mesh,
                              float scale, int light, int overlay, float[] tint, boolean glow) {
        if (mesh == null) {
            return;
        }
        textured(pose, buffers, mesh, scale, light, overlay, tint, mesh.texture());
    }

    static void textured(PoseStack pose, MultiBufferSource buffers, MeshModel mesh,
                         float scale, int light, int overlay, float[] tint, ResourceLocation texture) {
        VertexBuffer vbo = mesh.vbo(light, overlay);
        ShaderInstance shader = GameRenderer.getRendertypeEntityCutoutNoCullShader();
        if (vbo != null && shader != null && buffers instanceof MultiBufferSource.BufferSource) {
            renderStaticVbo(pose, vbo, shader, scale, light, tint, texture);
            return;
        }
        renderFallbackCpu(pose, buffers, mesh, scale, light, overlay, tint, texture);
    }

    private static void renderStaticVbo(PoseStack pose, VertexBuffer vbo, ShaderInstance shader,
                                        float scale, int light, float[] tint, ResourceLocation texture) {
        Minecraft mc = Minecraft.getInstance();
        Matrix4f mv = new Matrix4f(RenderSystem.getModelViewMatrix())
                .mul(pose.last().pose())
                .scale(scale, scale, scale);

        int prevTex0 = RenderSystem.getShaderTexture(0);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderTexture(0, texture);
        RenderSystem.setShaderColor(tint[0], tint[1], tint[2], tint[3]);
        mc.gameRenderer.lightTexture().turnOnLightLayer();
        try {
            vbo.bind();
            vbo.drawWithShader(mv, RenderSystem.getProjectionMatrix(), shader);
            VertexBuffer.unbind();
        } finally {
            mc.gameRenderer.lightTexture().turnOffLightLayer();
            RenderSystem.setShaderTexture(0, prevTex0);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.enableCull();
        }
    }

    private static void renderFallbackCpu(PoseStack pose, MultiBufferSource buffers, MeshModel mesh,
                                          float scale, int light, int overlay, float[] tint,
                                          ResourceLocation texture) {
        RenderType type = RenderType.entityCutoutNoCull(texture);
        VertexConsumer consumer = buffers.getBuffer(type);

        float[] positions = mesh.positions();
        float[] normals = mesh.normals();
        float[] uvs = mesh.uvs();
        int[] indices = mesh.indices();
        PoseStack.Pose last = pose.last();

        float r = tint[0];
        float g = tint[1];
        float b = tint[2];
        float a = tint[3];

        for (int i = 0; i < indices.length; i += 3) {
            for (int k = 0; k < 3; k++) {
                int v = indices[i + k];
                float x = positions[v * 3] * scale;
                float y = positions[v * 3 + 1] * scale;
                float z = positions[v * 3 + 2] * scale;
                consumer.addVertex(last, x, y, z)
                        .setColor(r, g, b, a)
                        .setUv(uvs[v * 2], uvs[v * 2 + 1])
                        .setOverlay(overlay)
                        .setLight(light)
                        .setNormal(last, normals[v * 3], normals[v * 3 + 1], normals[v * 3 + 2]);
            }
        }
    }

    public static void render(PoseStack pose, MultiBufferSource buffers, MeshModel mesh,
                              float scale, int light, int overlay) {
        render(pose, buffers, mesh, scale, light, overlay, DEFAULT_TINT, false);
    }
}
