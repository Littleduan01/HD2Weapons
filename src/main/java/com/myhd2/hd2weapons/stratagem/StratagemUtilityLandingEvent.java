package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.Event;

import java.util.UUID;

/** Lets the owning gameplay module reject a utility beacon before its call-in starts. */
public final class StratagemUtilityLandingEvent extends Event {
    private final ResourceLocation stratagemId;
    private final UUID callerId;
    private final UUID callInstanceId;
    private final ServerLevel level;
    private final net.minecraft.world.phys.Vec3 target;
    public net.minecraft.world.phys.Vec3 target(){return target;}
    private StratagemRejectReason rejection = StratagemRejectReason.NONE;

    public StratagemUtilityLandingEvent(ResourceLocation stratagemId, UUID callerId,
                                        ServerLevel level) {
        this(stratagemId, callerId, level, null);
    }

    public StratagemUtilityLandingEvent(ResourceLocation stratagemId, UUID callerId,
                                        ServerLevel level, UUID callInstanceId) {
        this(stratagemId,callerId,level,callInstanceId,null);
    }
    public StratagemUtilityLandingEvent(ResourceLocation stratagemId,UUID callerId,ServerLevel level,
                                         UUID callInstanceId,net.minecraft.world.phys.Vec3 target) {
        this.target=target;
        this.callInstanceId = callInstanceId;
        this.stratagemId = stratagemId;
        this.callerId = callerId;
        this.level = level;
    }

    public ResourceLocation stratagemId() { return stratagemId; }
    public UUID callInstanceId() { return callInstanceId; }
    public UUID callerId() { return callerId; }
    public ServerLevel level() { return level; }
    public StratagemRejectReason rejection() { return rejection; }

    public void reject(StratagemRejectReason reason) {
        if (reason != null && reason != StratagemRejectReason.NONE) {
            rejection = reason;
        }
    }
}
