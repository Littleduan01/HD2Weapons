package com.myhd2.hd2weapons.client;

import com.myhd2.hd2weapons.registry.HD2WeaponParticles;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;

/**
 * Minimal zero-size TaCZ explosion black-smoke suppressor.
 *
 * <p>Primary explosions render exclusively through {@link BlastVfxClient} and
 * {@code HD2VfxPipeline}. This lightweight placeholder preserves
 * {@link HD2WeaponParticles.BlastParticleOptions} codec compatibility and immediately discards
 * TaCZ's redirected smoke puffs.
 */
public class BlastParticle extends TextureSheetParticle {

    protected BlastParticle(ClientLevel level, double x, double y, double z,
                            HD2WeaponParticles.BlastParticleOptions options,
                            SpriteSet sprites) {
        super(level, x, y, z);
        this.setSprite(sprites.get(options.sprite().ordinal(),
                HD2WeaponParticles.Sprite.values().length));
        this.alpha = 0.0F;
        this.quadSize = 0.0F;
        this.lifetime = 1;
        this.hasPhysics = false;
        this.gravity = 0.0F;
    }

    @Override
    public void tick() {
        this.remove();
    }

    @Override
    public ParticleRenderType getRenderType() {
        return ParticleRenderType.NO_RENDER;
    }

    public static final class Provider implements ParticleProvider<HD2WeaponParticles.BlastParticleOptions> {
        private final SpriteSet sprites;

        public Provider(SpriteSet sprites) {
            this.sprites = sprites;
        }

        @Override
        public Particle createParticle(
                HD2WeaponParticles.BlastParticleOptions options, ClientLevel level,
                double x, double y, double z, double vx, double vy, double vz) {
            return new BlastParticle(level, x, y, z, options, this.sprites);
        }
    }
}
