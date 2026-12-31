package com.myhd2.hd2weapons.combat;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;

/**
 * One fragment thrown by an AC7 FLAK burst.
 * <p>
 * Extends {@link AbstractArrow} rather than implementing a projectile from scratch: it
 * already provides gravity, drag, per-entity and per-block collision, and a working
 * renderer, all of which a fragment needs. The only things changed are that it can
 * never be picked up and that it damages players as readily as mobs - HD2 flak is
 * indiscriminate, so standing in your own burst hurts.
 * <p>
 * Fragments are short-lived on purpose: 30 of them per shell, and a long life would
 * leave the world littered with drifting projectiles.
 */
public class ShrapnelEntity extends AbstractArrow implements KillCreditSource {

    /** Fragments vanish after this many ticks even if they hit nothing. */
    public static final int LIFETIME_TICKS = 40;

    /** Default AP4 preserved for AC-7 FLAK fragments and legacy saves. */
    public static final int DEFAULT_PENETRATION = 4;

    private static final EntityDataAccessor<Integer> DATA_PENETRATION =
            SynchedEntityData.defineId(ShrapnelEntity.class, EntityDataSerializers.INT);

    private int penetration = DEFAULT_PENETRATION;

    /**
     * The weapon to credit for a kill this fragment causes.
     *
     * <p>A fragment is thrown by a burst rather than fired by a gun, so it inherits nothing
     * from TaCZ's bullet and - left alone - its kills land on the death message and nowhere
     * else. The spawner stamps the weapon on. See {@link KillCredit}.
     */
    private KillCredit credit = KillCredit.NONE;

    /** Per-entity armor penetration (defaults to 4 for FLAK; set to 3 by frag grenades). */
    public int penetration() {
        if (this.entityData != null) {
            return this.entityData.get(DATA_PENETRATION);
        }
        return this.penetration;
    }

    /** Sets this fragment's armor penetration (clamped to >= 0). */
    public void setPenetration(int value) {
        int clamped = Math.max(0, value);
        this.penetration = clamped;
        if (this.entityData != null) {
            this.entityData.set(DATA_PENETRATION, clamped);
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_PENETRATION, DEFAULT_PENETRATION);
    }

    /** The weapon this fragment credits. Never null. */
    @Override
    public KillCredit killCredit() {
        return credit;
    }

    /** Stamps the weapon on, at spawn. Never pass null - use {@link KillCredit#NONE}. */
    public void setKillCredit(KillCredit credit) {
        this.credit = credit == null ? KillCredit.NONE : credit;
    }

    public ShrapnelEntity(EntityType<? extends ShrapnelEntity> type, Level level) {
        super(type, level);
        configure();
    }

    public ShrapnelEntity(EntityType<? extends ShrapnelEntity> type, Level level,
                          LivingEntity owner, ItemStack stack) {
        super(type, owner, level, stack, null);
        configure();
    }

    private void configure() {
        // Never retrievable: this is debris, not ammunition.
        this.pickup = Pickup.DISALLOWED;
        this.setBaseDamage(6.0D);
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide && this.tickCount > LIFETIME_TICKS) {
            this.discard();
        }
    }

    @Override
    protected void onHitEntity(EntityHitResult result) {
        super.onHitEntity(result);
        // AbstractArrow already applies damage; nothing extra is needed, but fragments
        // are consumed on impact so a single shard cannot hit twice.
        if (!this.level().isClientSide) {
            this.discard();
        }
    }

    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);
        if (!this.level().isClientSide) {
            this.discard();
        }
    }

    /**
     * Renders as a small iron shard rather than an arrow.
     * <p>
     * {@code ArrowRenderer} draws whatever this returns, so a nugget gives a metallic
     * fragment without writing a custom renderer or model.
     */
    @Override
    protected ItemStack getDefaultPickupItem() {
        return new ItemStack(Items.IRON_NUGGET);
    }

    /** Fragments are debris, never loot. */
    @Override
    protected boolean tryPickup(net.minecraft.world.entity.player.Player player) {
        return false;
    }

    // ------------------------------------------------------------------ persistence

    @Override
    public void addAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("Hd2ShrapnelPen", penetration());
        if (!this.credit.isEmpty()) {
            tag.putString("Hd2ShrapnelGun", this.credit.gunId().toString());
            tag.putString("Hd2ShrapnelGunDisplay", this.credit.gunDisplayId().toString());
        }
    }

    @Override
    public void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        setPenetration(tag.contains("Hd2ShrapnelPen")
                ? tag.getInt("Hd2ShrapnelPen")
                : DEFAULT_PENETRATION);
        if (tag.contains("Hd2ShrapnelGun")) {
            this.credit = KillCredit.of(
                    net.minecraft.resources.ResourceLocation.tryParse(
                            tag.getString("Hd2ShrapnelGun")),
                    net.minecraft.resources.ResourceLocation.tryParse(
                            tag.getString("Hd2ShrapnelGunDisplay")));
        }
    }
}
