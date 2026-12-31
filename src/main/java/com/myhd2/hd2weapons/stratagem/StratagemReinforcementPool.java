package com.myhd2.hd2weapons.stratagem;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 *  #2: per-player snapshot of the reinforcement pool that HD2Mission publishes
 * via {@link ReinforcementPoolEvent}. Same lifecycle reasoning as {@link StratagemAvailability}:
 * a per-player record whose owner is gone is growth with no reader, so callers remove entries
 * on logout/leave (entries are tiny and overwritten on every mission, so misses are cheap).
 */
public final class StratagemReinforcementPool {
    private static final Map<UUID, View> POOLS = new ConcurrentHashMap<>();

    private record View(int remaining, int initial, long supplyDueTick) {}

    private StratagemReinforcementPool() {}

    /** @return true when the view actually changed (gates a loadout re-send). */
    public static boolean onPool(UUID playerId, int remaining, int initial, long supplyDueTick) {
        View current = new View(remaining, initial, supplyDueTick);
        return !current.equals(POOLS.put(playerId, current));
    }

    /** @return remaining charges, or -1 when nothing has been published for this player. */
    public static int remaining(UUID playerId) {
        View view = POOLS.get(playerId);
        return view == null ? -1 : view.remaining();
    }

    /** @return initial pool size, or -1 when nothing has been published for this player. */
    public static int initial(UUID playerId) {
        View view = POOLS.get(playerId);
        return view == null ? -1 : view.initial();
    }

    /** @return ticks until the next supply, or 0 when there is no active countdown. */
    public static int supplyRemainingTicks(UUID playerId, long now) {
        View view = POOLS.get(playerId);
        if (view == null || now < 0L || view.supplyDueTick() <= now) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, view.supplyDueTick() - now);
    }

    public static void forget(UUID playerId) {
        if (playerId != null) POOLS.remove(playerId);
    }
}
