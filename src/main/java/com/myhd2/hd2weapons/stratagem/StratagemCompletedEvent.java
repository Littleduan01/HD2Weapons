package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.Event;

import java.util.UUID;

/** One successful player-owned beacon, regardless of how many shells it delivered. */
public final class StratagemCompletedEvent extends Event {
    private final ResourceKey<Level> dimension;
    private final UUID caller;

    StratagemCompletedEvent(StratagemCall call) {
        dimension = call.levelKey();
        caller = call.ownerId();
    }

    public ResourceKey<Level> dimension() { return dimension; }
    public UUID caller() { return caller; }
}
