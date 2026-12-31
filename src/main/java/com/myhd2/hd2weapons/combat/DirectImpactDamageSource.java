package com.myhd2.hd2weapons.combat;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Carries a confirmed contact and its armour penetration to the target's damage handler. */
public final class DirectImpactDamageSource extends DamageSource implements KillCreditSource {
    private final Entity hitbox;
    private final int penetration;
    private final float durableFraction;
    private final KillCredit credit;

    public DirectImpactDamageSource(Entity impactor, Entity owner, Entity hitbox, Vec3 contact,
                                    int penetration, KillCredit credit) {
        this(impactor, owner, hitbox, contact, penetration, 1.0F, credit);
    }

    public DirectImpactDamageSource(Entity impactor, Entity owner, Entity hitbox, Vec3 contact,
                                    int penetration, float durableFraction, KillCredit credit) {
        super(impactor.damageSources().fallingBlock(impactor).typeHolder(), impactor, owner, contact);
        this.hitbox = hitbox;
        this.penetration = penetration;
        this.durableFraction = durableFraction;
        this.credit = credit == null ? KillCredit.NONE : credit;
    }

    public Entity hitbox() { return hitbox; }
    public int penetration() { return penetration; }
    public float durableDamage(float amount) { return amount * durableFraction; }
    @Override public KillCredit killCredit() { return credit; }
}
