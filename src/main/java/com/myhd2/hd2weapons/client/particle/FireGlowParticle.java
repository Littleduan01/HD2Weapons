package com.myhd2.hd2weapons.client.particle;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.Mth;

/**
 * **自发光的火焰粒子** —— 凝固汽油弹地火用的那个。
 * <p>
 * 实测反馈：「火焰没亮光」。真因有两层：
 * <ol>
 *   <li>光照方块那一层（{@code StratagemFlash.place()} 的去重把火那一次的光挡掉了，
 *       见 FINAL REPORT 附录 W.1）；</li>
 *   <li><b>粒子自己那一层</b> —— 原版 {@code ParticleTypes.FLAME} 是**按世界光照渲染**的，
 *       所以夜里/坑里那一片火看起来是暗的。</li>
 * </ol>
 * 这个类解决第 ② 层：{@link #getLightColor} 直接返回满亮。
 * <p>
 * <b>为什么必须自定义粒子类型。</b> 原版 {@code FlameParticle} 的构造器是**包级私有**的，
 * 跨包继承不了；而且渲染光照是写死在粒子类里的，没有配置项能改。
 * 所以只能自己注册一个类型 —— 项目里已有同样的先例（{@code BlastParticle} 就是
 * {@code getLightColor() -> 0xF000F0}）。
 * <p>
 * <b>贴图用项目自己的 {@code hd2_fire} / {@code hd2_ember}</b>，不引原版
 * {@code minecraft:flame} —— 那会解析到 {@code assets/minecraft/...}，
 * 而 {@code tools/verify_deploy.py} 的贴图检查要求引用**在 jar 里存在**
 * （那条检查的初衷是"别写错路径导致品红方块"，不是"禁止引用原版"，
 * 但既然项目自己有两张火焰贴图，就没必要为它开特例）。
 * <p>
 * <b>火焰与余烬共用这一个类</b>，靠 {@link Factory} 里的尺寸系数与寿命区分。
 */
public class FireGlowParticle extends TextureSheetParticle {

    private final SpriteSet sprites;
    /** 起始尺寸系数。 */
    private final float sizeScale;
    /**
     * 起始"热度"（0..1）。每颗粒子随机 —— 火才有层次（有的黄白、有的橙红）。
     */
    private final float heat;

    FireGlowParticle(ClientLevel level, double x, double y, double z,
                     double vx, double vy, double vz, SpriteSet sprites,
                     float sizeScale, int lifetime) {
        super(level, x, y, z);
        this.sprites = sprites;
        this.sizeScale = sizeScale;
        this.lifetime = Math.max(1, lifetime);
        this.heat = 0.45F + level.random.nextFloat() * 0.55F;
        this.quadSize = (0.14F + level.random.nextFloat() * 0.10F) * sizeScale;
        // 速度参数是"撒布范围"（sendParticles 的 xd/yd/zd），不是真实速度 ——
        // 所以这里压到很小，让火苗几乎原地升起。
        this.setParticleSpeed(vx * 0.05D, vy * 0.06D + 0.015D, vz * 0.05D);
        // 负重力 = 往上飘。火焰不该往下掉。
        this.gravity = -0.012F;
        this.friction = 0.96F;
        this.hasPhysics = false;
        this.setSpriteFromAge(sprites);
        this.applyColour();
    }

    /**
     * 给贴图上色 —— <b>这一步不能省。</b>
     * <p>
     * {@code hd2_fire} / {@code hd2_ember} 是**纯灰度形状**（实测平均 RGB 230/230/230 与
     * 255/255/255，100% 灰度），颜色是留给代码上的。不上色的话粒子就是**白的** ——
     * 实测反馈：「火焰粒子变成白色的了」。
     * <p>
     * 色阶与 {@code BlastParticle} 的火球一致（黄白 → 橙 → 暗红），
     * 并且随年龄变冷：火苗根部亮、顶端红。
     */
    private void applyColour() {
        float progress = (float) this.age / this.lifetime;
        // 越烧越冷：热度随年龄衰减。
        float h = this.heat * (1.0F - progress * 0.85F);
        this.setColor(1.0F,
                Mth.clamp(0.28F + h * 0.66F, 0.0F, 1.0F),
                Mth.clamp(0.04F + h * 0.46F, 0.0F, 1.0F));
    }

    @Override
    public void tick() {
        super.tick();
        if (this.age % 2 == 0) {
            this.setSpriteFromAge(this.sprites);
        }
        // 越烧越小 + 越烧越淡（贴图本身也有 alpha 渐变，这里是叠加一层收尾）。
        this.quadSize *= 0.96F;
        float progress = (float) this.age / this.lifetime;
        this.alpha = Math.max(0.0F, 0.92F - 0.75F * progress);
        this.applyColour();
    }

    @Override
    public ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
    }

    /**
     * **满亮 —— 这个类存在的唯一理由。**
     * <p>
     * {@code 0xF000F0} 就是"天空光 15 + 方块光 15"打包出来的值，也就是原版给
     * 火焰、闪电、附魔光效这类自发光粒子用的常数。返回它 = **不参与世界光照计算**，
     * 所以在漆黑的坑里、夜里，火苗照样是亮的。
     * <p>
     * 注意它**不照亮别的东西**（那要靠光源方块或客户端光照注入，见附录 W.4）。
     * 这一层只保证"火本身看得见"。
     */
    @Override
    protected int getLightColor(float partialTick) {
        return 0xF000F0;
    }

    /**
     * 工厂。两个粒子类型（火焰 / 余烬）共用它，靠 {@code sizeScale} 与 {@code lifetime} 区分。
     *
     * @param sizeScale 尺寸系数（火焰大、余烬小）
     * @param lifetime  寿命（tick）
     */
    public record Factory(SpriteSet sprites, float sizeScale, int lifetime)
            implements ParticleProvider<SimpleParticleType> {

        @Override
        public Particle createParticle(SimpleParticleType type, ClientLevel level,
                                       double x, double y, double z,
                                       double vx, double vy, double vz) {
            return new FireGlowParticle(level, x, y, z, vx, vy, vz, this.sprites,
                    this.sizeScale, this.lifetime);
        }
    }
}
