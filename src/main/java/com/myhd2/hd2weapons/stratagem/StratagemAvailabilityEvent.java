package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.Event;

/**
 * "This player can currently reach an objective that uses this stratagem".
 *
 * <p><b>Why an event and not a query.</b> A {@link StratagemDefinition.Category#OBJECTIVE} stratagem —
 * {@code hd2weapons:data_upload} is the only one today — is a mission stratagem: HD2 only offers it
 * while you are standing at the thing it operates. Deciding that requires knowing where the mission's
 * objectives are and who is near one, and that knowledge lives in <b>HD2Objectives</b>. The dependency
 * direction is one-way ({@code HD2Objectives → HD2Enemies → HD2Weapons},), so
 * HD2Weapons cannot ask. It subscribes instead: whoever knows publishes the fact, and this class is
 * the shape of that fact.
 *
 * <p><b>⚠️ This is a statement, not a permission.</b> Acting on a stratagem is authorised entirely by
 * {@link StratagemService}'s own sequence handling — the range, world, liveness and state checks — and
 * nothing here changes that. A player who enters the sequence from the far side of the map still gets
 * it processed exactly as before; this event only decides whether the <i>option is listed</i>. That
 * split is deliberate: the loadout is a menu, not a gate, and conflating the two is how a UI bug
 * becomes an access-control bug.
 *
 * <p><b>Not a verdict either.</b> There is no accept/reject return value. The publisher states
 * {@link #available()} true or false and HD2Weapons records it.
 */
public final class StratagemAvailabilityEvent extends Event {

    private final java.util.UUID playerId;
    private final ResourceLocation stratagemId;
    private final boolean available;

    public StratagemAvailabilityEvent(java.util.UUID playerId, ResourceLocation stratagemId,
                                      boolean available) {
        this.playerId = playerId;
        this.stratagemId = stratagemId;
        this.available = available;
    }

    /** The player whose menu this concerns. */
    public java.util.UUID playerId() {
        return playerId;
    }

    /** Which stratagem. Unknown ids are ignored by the listener rather than trusted. */
    public ResourceLocation stratagemId() {
        return stratagemId;
    }

    /** True when the option should be listed for this player right now. */
    public boolean available() {
        return available;
    }

    @Override
    public String toString() {
        return "StratagemAvailability[" + playerId + " " + stratagemId + "=" + available + "]";
    }
}
