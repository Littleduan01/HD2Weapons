package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.myhd2.hd2weapons.registry.HD2WeaponItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * 把战备球画进手里 —— 一个真正的 3D 模型，不是一张平面贴图。
 * <p>
 * <b>为什么不用原版 {@code item/generated}。</b> 那是一张 16×16 的平面图，拿在手上是一片纸。
 * 实测反馈"效果不好"就是这个。而我们已经有 HD2 提取的球网格（{@code impact_grenade}，
 * 1094 面）和自写的三角渲染器，把它画进手里只需要一个
 * {@link BlockEntityWithoutLevelRenderer} —— **零新增依赖**。
 * <p>
 * <b>为什么不用第三方手雷 mod。</b> 调研过三个候选：Grenadier 是 All Rights Reserved
 * （不是开源）且强制依赖 Veil；JustGrenades 是 MIT 但只有 Fabric + MC 26.1，
 * 跟本项目锁定的 1.21.1 NeoForge 不兼容；TaCZ 里根本没有手雷系统。
 * 而且我们缺的是"手上那个模型"，不是一整套手雷玩法 —— 引一个 mod 只为拿一个模型不划算。
 * <p>
 * <b>动画。</b> 两个状态之间用一个平滑量 {@code aimProgress} 过渡：
 * <ul>
 *   <li>平时：球握在手里，缓慢自转</li>
 *   <li>瞄准（长按右键）：球**举起来并往镜头方向送** —— 但那个位移在
 *       {@link StratagemBallClientExtensions#applyForgeHandTransform} 里做，
 *       不在这里。这里只管球本身长什么样。</li>
 * </ul>
 */
public class StratagemBallItemRenderer extends BlockEntityWithoutLevelRenderer {

    /** 球的直径（单位方块空间是 1×1×1，所以 0.42 ≈ 手里一颗小球）。 */
    private static final float BALL_SCALE = 0.42F;

    /**
     * 瞄准时 FOV 的缩放系数 —— "像用望远镜一样把视角往前放大一点点"。
     * <p>
     * <b>不是原版望远镜那个 10 倍。</b> 原版 {@code AbstractClientPlayer} 用 {@code 0.1}
     * （10 倍变焦），对"举起来看一眼落点"来说太夸张，会完全失去周边视野。
     * 0.75 约等于 1.33 倍，刚好"放大一点点"。
     */
    public static final double AIM_FOV_SCALE = 0.75D;

    public StratagemBallItemRenderer() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(),
                Minecraft.getInstance().getEntityModels());
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose,
                             MultiBufferSource buffers, int light, int overlay) {
        MeshModel mesh = MeshModel.get("stratagem_ball");
        if (mesh == null) {
            return;
        }
        pose.pushPose();
        // 模型空间是 [0,1]³、原点在角上 —— 先挪到中心。
        pose.translate(0.5F, 0.5F, 0.5F);

        // 缓慢自转。用游戏时间而不是墙上时间：暂停时球也该停。
        float spin = (Minecraft.getInstance().level == null ? 0.0F
                : Minecraft.getInstance().level.getGameTime() % 240L) / 240.0F * 360.0F;
        pose.mulPose(Axis.YP.rotationDegrees(spin));

        // 注意：**这里不再做瞄准偏移**。手的位置（含"举起来"）统一由
        // StratagemBallClientExtensions.applyForgeHandTransform 负责 ——
        // 分两处做的话，改一个数要看两个地方，而且两边会互相抵消。
        // 这里只负责"球本身长什么样"。

        // GUI 里要全亮，否则背包里那颗球是黑的。
        int packedLight = context == ItemDisplayContext.GUI ? LightTexture.FULL_BRIGHT : light;
        var data=stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        var tag=data!=null ? data.copyTag() : null;
        boolean supply=tag!=null && tag.getBoolean("hd2_supply");
        boolean blue=tag!=null && tag.getBoolean("hd2_blue");
        float[] tint=(!supply && blue) ? StratagemBeaconRenderer.BLUE_BALL_TINT : new float[]{1,1,1,1};
        MeshRenderer.textured(pose,buffers,mesh,BALL_SCALE,packedLight,OverlayTexture.NO_OVERLAY,
                tint,supply?StratagemBeaconRenderer.SUPPLY_TEXTURE:mesh.texture());
        pose.popPose();
    }

    /** 只有手里拿着战备球、并且正在瞄准时才让 FOV 缩放生效。 */
    public static boolean zoomActive() {
        Minecraft minecraft = Minecraft.getInstance();
        // 不设 0.01 之类的阈值 —— 那会在收尾时让缩放「啪」地断掉一下。
        // 反正 aimProgress 到 0 时缩放系数本来就是 1.0（无变化）。
        return minecraft.player != null
                && minecraft.player.getMainHandItem().is(HD2WeaponItems.STRATAGEM_BALL.get())
                && StratagemClientState.aimProgress() > 0.0F;
    }
}
