package com.myhd2.hd2weapons.registry;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Particle types owned by HD2Weapons.
 * <p>
 * <b>Why a bespoke type instead of vanilla {@code EXPLOSION}.</b> The vanilla explosion
 * sprite is a FIXED SIZE - one puff covers the same number of screen pixels whether the
 * blast is 3 blocks across or 24. Scaling only the count and the spread therefore produces
 * the same-looking fireball at every radius, just with more gaps in it, which is exactly
 * the "the blast range and the effect size do not match" report. A particle that carries
 * its own size can actually grow with the blast.
 * <p>
 * The sprites are Helldivers 2's own, taken from the HD2-derived gunpack that already ships
 * in this repo ({@code vendor/gunpacks/zeta_helldivers/assets/zeta/effeks/Texture/}). They
 * are greyscale + alpha, which is what lets one texture be tinted per effect - white for
 * the shockwave, orange for the fire.
 */
public final class HD2WeaponParticles {

    /**
     * Whether HD2's own blast effect is used, or the vanilla particles are left alone.
     *
     * <p>Defaults to OFF so that a community explosion mod (Explosive Enhancement and its
     * relatives) has a clean channel to work with. Those mods mixin into
     * {@code Explosion#finalizeExplosion} and add their own particles; if this mod also
     * substitutes the two explosion particle slots, the two effects draw on top of each
     * other and neither reads properly.
     *
     * <p>A system property rather than a config file: this mod has no config system, and
     * adding one for a single boolean would be more machinery than the decision deserves.
     * Pass {@code -Dhd2.hd2blast=true} to put HD2's effect back - useful for comparing the
     * two, which is exactly how this default was chosen.
     */
    public static final boolean HD2_BLAST_ENABLED =
            Boolean.parseBoolean(System.getProperty("hd2.hd2blast", "true"));

    public static final DeferredRegister<ParticleType<?>> PARTICLE_TYPES =
            DeferredRegister.create(Registries.PARTICLE_TYPE, HD2Weapons.MOD_ID);

    public static final DeferredHolder<ParticleType<?>, ParticleType<BlastParticleOptions>> BLAST =
            PARTICLE_TYPES.register("blast", () -> new ParticleType<>(false) {
                @Override
                public MapCodec<BlastParticleOptions> codec() {
                    return BlastParticleOptions.CODEC;
                }

                /**
                 * NeoForge 1.21 added this alongside {@code codec()}: the MapCodec is for
                 * the JSON / command path, this one is what actually crosses the wire when
                 * the server spawns a particle on a client.
                 */
                @Override
                public StreamCodec<? super RegistryFriendlyByteBuf, BlastParticleOptions>
                        streamCodec() {
                    return BlastParticleOptions.STREAM_CODEC;
                }
            });

    /**
     * 凝固汽油弹地火用的**自发光**火焰 / 余烬粒子（按用户要求保留）。
     * 渲染时直接取满亮，不参与世界光照计算。
     */
    public static final DeferredHolder<ParticleType<?>, SimpleParticleType> HD2_FIRE_GLOW =
            PARTICLE_TYPES.register("hd2_fire_glow", () -> new SimpleParticleType(false));
    public static final DeferredHolder<ParticleType<?>, SimpleParticleType> HD2_EMBER_GLOW =
            PARTICLE_TYPES.register("hd2_ember_glow", () -> new SimpleParticleType(false));

    private HD2WeaponParticles() {
    }

    public static void register(net.neoforged.bus.api.IEventBus bus) {
        PARTICLE_TYPES.register(bus);
    }

    /**
     * Which of the HD2 sprites to draw.
     *
     * <p>The declaration order MUST match assets/hd2weapons/particles/blast.json - the
     * particle picks its sprite by ordinal, and a mismatch draws the wrong picture with no
     * error anywhere.
     */
    public enum Sprite {
        /** The fireball itself. */
        FIRE,
        /** The expanding ring. */
        SHOCKWAVE,
        /** Small bright flecks thrown outwards. */
        STAR,
        /** The impact starburst (not used by the blast). */
        HIT,
        /** The white core flash. */
        FLASH,
        /** Grey smoke - three layers of this are most of HD2's explosion. */
        SMOKE,
        /** Soft fog, the longest-lived layer. */
        FOG,
        /** Electric arcs - HD2's plasma blasts are electric, not just blue. */
        ELECTRIC,
        /** Embers thrown clear of the blast. */
        EMBER
    }

    /**
     * Which of HD2's explosions to build.
     *
     * <p>Read off HD2's own effect files. {@code explosion} and {@code heat} are the same
     * seven nodes, so most explosives share one effect; the special weapons do not.
     *
     * <p><b>Carried on the DIRECTOR's {@link Sprite}</b>, which is otherwise unused - the
     * director is invisible, it exists only to emit. That keeps the profile out of the wire
     * format for the sub-particles, which never need it.
     */
    public enum Profile {
        /** HD2 {@code explosion}: smoke x3, fire, shockwave, flash, debris. */
        NORMAL,
        /** HD2 {@code epoch_rays}: electric arcs and two flashes. Plasma weapons. */
        PLASMA,
        /** HD2 {@code ultimatum}: six smoke layers, 258 particles, seven seconds. */
        BIG,
        /** Incendiaries: fire that lingers and throws embers, no shockwave. */
        INCENDIARY
    }

    /** Maps a director's sprite to the profile it builds. */
    public static Profile profileOf(Sprite directorSprite) {
        return switch (directorSprite) {
            case ELECTRIC -> Profile.PLASMA;
            case FLASH -> Profile.BIG;
            case EMBER -> Profile.INCENDIARY;
            default -> Profile.NORMAL;
        };
    }

    /**
     * A blast particle with an explicit size.
     *
     * @param size   edge length in blocks - the whole point of this type
     * @param sprite which HD2 sprite to draw
     * @param life   lifetime in ticks, so a big blast can linger longer than a small one
     * @param tint   0xRRGGBB, or 0 to use the sprite's built-in colouring. HD2's plasma
     *               rounds burst blue and its explosives orange, so one shared effect for
     *               every weapon reads as wrong the moment two of them are fired.
     * @param director
     *        true for the single particle vanilla actually spawns at the blast centre; it
     *        stops itself, emits the whole effect, and disappears. See {@code BlastParticle}
     *        for why this indirection is forced on us.
     */
    public record BlastParticleOptions(float size, Sprite sprite, int life, boolean director,
                                       int tint)
            implements ParticleOptions {

        /** Packed 0xRRGGBB. 0 means "use the sprite's own default". */
        public int red() {
            return (this.tint >> 16) & 0xFF;
        }

        public int green() {
            return (this.tint >> 8) & 0xFF;
        }

        public int blue() {
            return this.tint & 0xFF;
        }

        public static final MapCodec<BlastParticleOptions> CODEC =
                RecordCodecBuilder.mapCodec(inst -> inst.group(
                        Codec.FLOAT.fieldOf("size").forGetter(BlastParticleOptions::size),
                        Codec.STRING.xmap(Sprite::valueOf, Enum::name)
                                .fieldOf("sprite").forGetter(BlastParticleOptions::sprite),
                        Codec.INT.fieldOf("life").forGetter(BlastParticleOptions::life),
                        Codec.BOOL.fieldOf("director").forGetter(BlastParticleOptions::director),
                        Codec.INT.fieldOf("tint").forGetter(BlastParticleOptions::tint)
                ).apply(inst, BlastParticleOptions::new));

        /**
         * The wire format.
         * <p>
         * The sprite travels as its ordinal rather than as a string: this is sent once per
         * particle and a blast can be a hundred of them, so the name would be pure overhead.
         */
        public static final StreamCodec<RegistryFriendlyByteBuf, BlastParticleOptions>
                STREAM_CODEC = StreamCodec.composite(
                        ByteBufCodecs.FLOAT, BlastParticleOptions::size,
                        ByteBufCodecs.VAR_INT, o -> o.sprite().ordinal(),
                        ByteBufCodecs.VAR_INT, BlastParticleOptions::life,
                        ByteBufCodecs.BOOL, BlastParticleOptions::director,
                        ByteBufCodecs.VAR_INT, BlastParticleOptions::tint,
                        (size, ord, life, director, tint) -> new BlastParticleOptions(
                                size, Sprite.values()[Math.floorMod(ord, Sprite.values().length)],
                                life, director, tint));

        @Override
        public ParticleType<?> getType() {
            return BLAST.get();
        }
    }
}
