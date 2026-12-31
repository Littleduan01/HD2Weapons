package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.Event;

import java.util.UUID;

/**
 * A thrown UTILITY stratagem reached its server-authoritative resolved point.
 *
 * <p>Consumers recheck their own mission state. They may attach a rejection for the calling HUD
 * without exposing target selection or resource accounting to HD2Weapons.
 */
public final class StratagemUtilityResolveEvent extends Event {
    private final UUID callInstanceId;
    private final UUID callerId;
    private final ResourceLocation stratagemId;
    private final String dimensionKey;
    private final double x;
    private final double y;
    private final double z;
    private final long gameTick;
    private StratagemRejectReason rejection = StratagemRejectReason.NONE;

    public StratagemUtilityResolveEvent(UUID callInstanceId, UUID callerId,
                                        ResourceLocation stratagemId, String dimensionKey,
                                        double x, double y, double z, long gameTick) {
        this.callInstanceId = callInstanceId;
        this.callerId = callerId;
        this.stratagemId = stratagemId;
        this.dimensionKey = dimensionKey;
        this.x = x;
        this.y = y;
        this.z = z;
        this.gameTick = gameTick;
    }

    public UUID callInstanceId() { return callInstanceId; }
    public UUID callerId() { return callerId; }
    public ResourceLocation stratagemId() { return stratagemId; }
    public String dimensionKey() { return dimensionKey; }
    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public long gameTick() { return gameTick; }
    public StratagemRejectReason rejection() { return rejection; }

    public void reject(StratagemRejectReason reason) {
        if (reason != null && reason != StratagemRejectReason.NONE) {
            rejection = reason;
        }
    }
}
