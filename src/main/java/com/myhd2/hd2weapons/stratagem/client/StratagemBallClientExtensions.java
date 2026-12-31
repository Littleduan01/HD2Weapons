package com.myhd2.hd2weapons.stratagem.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.myhd2.hd2weapons.registry.HD2WeaponItems;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;

/**
 * 战备球的客户端扩展：3D 手持模型 + 第一人称手部姿势 + 手臂姿势。
 * <p>
 * <b>三个钩子各管一件事。</b>
 * <ul>
 *   <li>{@link #getCustomRenderer()} —— 让物品不再画成一张平面贴图，
 *       改由 {@link StratagemBallItemRenderer} 画 HD2 提取的 3D 球网格。</li>
 *   <li>{@link #applyForgeHandTransform} —— **接管第一人称的手部变换**。
 *       这是"手往前伸一点、瞄准时举起来"的实现位置。</li>
 *   <li>{@link #getArmPose} —— 第三人称的手臂姿势（瞄准时用原版的望远镜姿势）。</li>
 * </ul>
 */
public final class StratagemBallClientExtensions implements IClientItemExtensions {

    /** 只建一次 —— 渲染器本身无状态，没必要每次问都新建。 */
    private static BlockEntityWithoutLevelRenderer renderer;

    // ---- 第一人称手位（相对摄像机，单位：格）----

    /** 平时的手位：比原版 {@code applyItemArmTransform} 往前一点、抬一点。 */
    private static final float REST_X = 0.56F;
    private static final float REST_Y = -0.48F;
    private static final float REST_Z = -0.78F;

    /** 瞄准时的手位：往中间收、抬到接近视线高度、再往镜头送一点。 */
    private static final float AIM_X = 0.22F;
    private static final float AIM_Y = -0.10F;
    private static final float AIM_Z = -0.60F;

    @Override
    public BlockEntityWithoutLevelRenderer getCustomRenderer() {
        if (renderer == null) {
            renderer = new StratagemBallItemRenderer();
        }
        return renderer;
    }

    /**
     * 接管第一人称的手部变换。
     * <p>
     * <b>为什么必须接管。</b> 原版的 {@code applyItemArmAttackTransform} 会按
     * {@code swingProcess} 把物品往前倒 —— 那正是实测反馈的"右键物品会一直往前倒，
     * 像原版拿剑攻击一样"。而且**光取消输入事件是没用的**：
     * {@code InteractionKeyMappingTriggered.setSwingHand} 的文档明写
     * "无论事件是否被取消都生效"，挥手动作照样播。
     * 返回 {@code true} 之后原版这一整套变换被整个跳过，球的位置完全由这里决定。
     * <p>
     * <b>位置在两个状态之间插值</b>，插值量就是 {@code aimProgress}：
     * 平时手往前伸一点握着球；瞄准时手往中间收、抬到接近视线高度，
     * 配合 FOV 缩放读起来就是"举起来当望远镜看"。
     * <p>
     * ⚠️ 下面六个常量全是按几何估的 **POC**，没有一帧实机画面。要调的就是它们。
     */
    @Override
    public boolean applyForgeHandTransform(PoseStack pose, LocalPlayer player, HumanoidArm arm,
                                           ItemStack itemInHand, float partialTick,
                                           float equipProcess, float swingProcess) {
        if (!itemInHand.is(HD2WeaponItems.STRATAGEM_BALL.get())) {
            return false;
        }
        int side = arm == HumanoidArm.RIGHT ? 1 : -1;
        // 用插值版 —— 这个方法是每帧调的（见 StratagemClientState.aimProgress(float)）。
        float aim = StratagemClientState.aimProgress(partialTick);

        // 手位：平时 → 瞄准 之间插值。装备过程中原版会让手往下沉一点，这里保留同样的手感。
        pose.translate(
                side * Mth.lerp(aim, REST_X, AIM_X),
                Mth.lerp(aim, REST_Y, AIM_Y) + equipProcess * -0.6F,
                Mth.lerp(aim, REST_Z, AIM_Z));

        // 手腕内旋：平时略微外翻，瞄准时把球转到镜头正前。
        pose.mulPose(Axis.YP.rotationDegrees(side * Mth.lerp(aim, -12.0F, -30.0F)));
        pose.mulPose(Axis.XP.rotationDegrees(Mth.lerp(aim, 4.0F, -8.0F)));

        // true = 跳过原版其余变换（含把物品往前倒的挥击变换）。
        return true;
    }

    @Override
    public HumanoidModel.ArmPose getArmPose(LivingEntity entity, InteractionHand hand,
                                            ItemStack stack) {
        // 第三人称：瞄准时用原版给望远镜写的姿势（手抬到脸前）。
        // 不瞄准时返回 null（= 用默认姿势），否则走路也会一直举着手。
        if (hand == InteractionHand.MAIN_HAND && StratagemClientState.aimProgress() > 0.5F) {
            return HumanoidModel.ArmPose.SPYGLASS;
        }
        return null;
    }
}
