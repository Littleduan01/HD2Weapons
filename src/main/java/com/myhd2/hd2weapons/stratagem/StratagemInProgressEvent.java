package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * "This player already has this objective's effect running" (data upload,  follow-up).
 *
 * <p><b>Why this is separate from {@link StratagemAvailabilityEvent}.</b> The two say different things
 * and are published at different moments. Availability answers "should the option be listed here" and
 * changes as the player walks. This answers "is the thing it does already under way" and changes twice
 * per upload. Folding them into one event would mean one flag carrying two meanings, and the first
 * caller to set it would silently change the other behaviour — the shape of bug this project keeps
 * finding.
 *
 * <p><b>Why it exists at all.</b> Without it, re-dialling the upload sequence while an upload is
 * running consumes a charge and starts the cooldown, because
 * {@link StratagemService#resolveSelf} applies the cost as soon as the stratagem is usable and has no
 * idea what the objective side is doing. The player's report was "while it is uploading I should not
 * be able to enter it again"; the cost is the part that makes that more than cosmetic.
 *
 * <p><b>⚠️ A statement, not a verdict.</b> Same as {@link StratagemAvailabilityEvent}: the publisher
 * reports a fact and the listener records it. Authorisation for anything a stratagem does stays in
 * {@link StratagemService}'s own sequence handling.
 */
public final class StratagemInProgressEvent extends net.neoforged.bus.api.Event {

    private final UUID playerId;
    private final ResourceLocation stratagemId;
    private final boolean inProgress;
    private final float progress;

    public StratagemInProgressEvent(UUID playerId, ResourceLocation stratagemId,
                                    boolean inProgress, float progress) {
        this.playerId = playerId;
        this.stratagemId = stratagemId;
        this.inProgress = inProgress;
        this.progress = progress;
    }

    /** The player the effect is running for. */
    public UUID playerId() {
        return playerId;
    }

    /** Which stratagem's effect. Unknown ids are ignored by the listener. */
    public ResourceLocation stratagemId() {
        return stratagemId;
    }

    /** True while the effect is running and a second entry would be wasted. */
    public boolean inProgress() {
        return inProgress;
    }

    /**
     * How far along the effect is, 0..1.
     *
     * <p>Carried on the same event rather than published separately because it changes for exactly the
     * same reason {@link #inProgress} does and is meaningless without it — a progress figure for
     * something that is not running has no reader. The stratagem bar draws it in place of the input
     * code, which is what the player sees in HD2 while an upload runs.
     *
     * <p>The publisher is expected to send this on a throttle, not every tick: a bar that moves in
     * whole percent is indistinguishable from one that moves every tick, and the packets are not free.
     */
    public float progress() {
        return progress;
    }

    @Override
    public String toString() {
        return "StratagemInProgress[" + playerId + " " + stratagemId + "=" + inProgress
                + " " + progress + "]";
    }
}
