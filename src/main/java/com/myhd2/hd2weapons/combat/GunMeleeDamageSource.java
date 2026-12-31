package com.myhd2.hd2weapons.combat;

import com.tacz.guns.api.item.IGun;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;

/** Distinguishes a gun bash from a normal attack even when the same gun is held. */
public final class GunMeleeDamageSource extends DamageSource implements KillCreditSource {
    public static final float STANDARD = 60.0F;
    public static final float DURABLE = 60.0F;
    public static final int PENETRATION = 2;
    public static final float STAGGER = 400.0F;

    private final KillCredit credit;

    public GunMeleeDamageSource(DamageSource original, ServerPlayer player) {
        super(original.typeHolder(), player, player);
        var stack = player.getMainHandItem();
        var gun = IGun.getIGunOrNull(stack);
        credit = gun == null ? KillCredit.NONE : KillCredit.of(gun.getGunId(stack), gun.getGunDisplayId(stack));
    }

    @Override public KillCredit killCredit() { return credit; }
}
