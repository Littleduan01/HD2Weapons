package com.myhd2.hd2weapons.stratagem;

import net.neoforged.bus.api.Event;

import java.util.UUID;

/**
 *  #2: the authoritative reinforcement pool lives in HD2Mission
 * ({@code MissionSquadRuntime.reinforcementPool}) — HD2Weapons cannot read it, so the
 * facts arrive as an event, mirroring {@link StratagemAvailabilityEvent}'s one-way
 * arrangement. HD2Mission publishes the pool and supply deadline for the stratagem row.
 */
public final class ReinforcementPoolEvent extends Event {
    private final UUID playerId;
    private final int remaining;
    private final int initial;
    private final long supplyDueTick;

    public ReinforcementPoolEvent(UUID playerId, int remaining, int initial) {
        this(playerId, remaining, initial, -1L);
    }

    public ReinforcementPoolEvent(UUID playerId, int remaining, int initial, long supplyDueTick) {
        this.playerId = playerId;
        this.remaining = remaining;
        this.initial = initial;
        this.supplyDueTick = supplyDueTick;
    }

    public UUID playerId() { return playerId; }
    public int remaining() { return remaining; }
    public int initial() { return initial; }

    /** Overworld game tick when supply is ready, or -1 when idle. */
    public long supplyDueTick() { return supplyDueTick; }
}
