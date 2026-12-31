package com.myhd2.hd2weapons.combat;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.Event;

/**
 * Decoupled server-side damage request posted by {@link com.myhd2.hd2weapons.stratagem.StratagemGroundFire}
 * once per second per deduplicated burning target.
 *
 * <p>Eliminates spawning and discarding a transient {@link BlastEntity} per target per second
 * while preserving one-way dependency order ({@code HD2Enemies -> HD2Weapons}) and full
 * armor-penetration / per-part {@code TerminidDamagePipeline} settlement in {@code HD2Enemies}.
 *
 * <p>If no subscriber handles the target, {@code StratagemGroundFire} applies standard fire
 * damage to the non-Terminid {@link LivingEntity}.
 */
public final class GroundFireDamageEvent extends Event {

    private final ServerLevel level;
    private final LivingEntity target;
    private final Vec3 origin;
    private final float damage;
    private final float radius;
    private final int penetration;
    private final Entity owner;
    private final KillCredit credit;
    private boolean handled;

    public GroundFireDamageEvent(ServerLevel level, LivingEntity target, Vec3 origin,
                                 float damage, float radius, int penetration,
                                 Entity owner, KillCredit credit) {
        this.level = level;
        this.target = target;
        this.origin = origin == null ? Vec3.ZERO : origin;
        this.damage = damage;
        this.radius = radius;
        this.penetration = penetration;
        this.owner = owner;
        this.credit = credit == null ? KillCredit.NONE : credit;
    }

    public ServerLevel level() {
        return level;
    }

    public LivingEntity target() {
        return target;
    }

    public Vec3 origin() {
        return origin;
    }

    public float damage() {
        return damage;
    }

    public float radius() {
        return radius;
    }

    public int penetration() {
        return penetration;
    }

    public Entity owner() {
        return owner;
    }

    public KillCredit credit() {
        return credit;
    }

    public void markHandled() {
        this.handled = true;
    }

    public boolean isHandled() {
        return handled;
    }
}
