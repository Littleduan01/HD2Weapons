package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Which {@link StratagemDefinition.Category#OBJECTIVE} stratagems each player currently has listed.
 *
 * <p><b>What this is for.</b> A mission stratagem is offered only while the player is at the thing it
 * operates — HD2 shows "上传数据" in the bar when you stand at the terminal, and not otherwise. This
 * class holds that per-player answer so {@link StratagemService#sendLoadout} can leave the option out
 * when it does not apply.
 *
 * <p><b>Who fills it.</b> Not HD2Weapons: deciding "is this player near an objective" needs the
 * mission's objective list, which belongs to HD2Objectives, and the dependency runs one way
 * (). So HD2Objectives publishes {@link StratagemAvailabilityEvent} and
 * {@link #onAvailability} records it. Until something publishes, every objective stratagem is
 * <b>unavailable</b> — see the default below for why that is the right way round.
 *
 * <p><b>Why the default is "not available" rather than "available".</b> Two failure modes are
 * possible: hiding an option that should be there, or showing one that should not. Hiding is
 * recoverable and visible — the player sees the terminal and no option, which reads as a bug in the
 * objective. Showing it everywhere is invisible: the bar simply looks normal and the player finds out
 * by dialling a code that does nothing. The same reasoning as the demolition default of "an unknown
 * weapon is a grenade": when in doubt, fail toward the state that is noticeable.
 *
 * <p><b>Bounded.</b> Keyed by player UUID and holding one small set each. Every exit path —
 * logout, death, dimension change, world unload, server stop — calls {@link #forget} or
 * {@link #clear}, and {@link #trackedPlayers()} exists so a test can assert it returns to zero. A map
 * keyed by player id that is never pruned is exactly the unbounded growth forbids.
 */
public final class StratagemAvailability {

    /** player → the objective stratagems currently listed for them. */
    private static final Map<UUID, Set<ResourceLocation>> AVAILABLE = new HashMap<>();

    /**
     * player → the objective stratagems whose effect is currently running for them.
     *
     * <p>Separate from {@link #AVAILABLE} because it answers a different question at a different
     * moment: a menu entry is offered while you stand at the terminal, but "already uploading" is true
     * only while the bar moves. See {@link StratagemInProgressEvent}.
     */
    private static final Map<UUID, Set<ResourceLocation>> IN_PROGRESS = new HashMap<>();

    /**
     * player → stratagem → how far along, 0..1.
     *
     * <p>Separate from {@link #IN_PROGRESS} so that "is it running" stays a membership test on a set,
     * and the fraction can be overwritten every time the publisher reports without churning the set.
     */
    private static final Map<UUID, Map<ResourceLocation, Float>> PROGRESS = new HashMap<>();

    private StratagemAvailability() {
    }

    /**
     * Records one publisher's answer and reports whether anything actually changed.
     *
     * <p>The return value is what keeps this off the hot path: the caller only re-sends a loadout when
     * the answer moved, so a publisher that repeats itself every tick costs a set lookup and no
     * packets. Without it, "availability is recomputed often" would become "the loadout is broadcast
     * often", which is the per-tick sync the work order forbids.
     *
     * @return true when this changed the answer, i.e. a loadout re-send is warranted
     */
    public static boolean onAvailability(UUID playerId, ResourceLocation stratagemId,
                                        boolean available) {
        if (playerId == null || stratagemId == null) {
            return false;
        }
        // No registry lookup here, deliberately. It would be a defensive check with no reader — the
        // set is only ever consulted through `isListed`, which is handed a definition the caller
        // already resolved — and it would drag `StratagemRegistry` (Gson, ResourceManager) into this
        // class, which is the one thing that must not happen: this class is covered by
        // tools/sim_stratagem.py, whose list of production classes is restricted to those that depend
        // on nothing but ResourceLocation, ResourceKey and the JDK. A defensive check that costs the
        // class its offline verification is a bad trade.
        Set<ResourceLocation> set = AVAILABLE.computeIfAbsent(playerId, k -> new HashSet<>());
        boolean changed = available ? set.add(stratagemId) : set.remove(stratagemId);
        if (set.isEmpty()) {
            // Do not keep an empty set for every player who has ever walked past a terminal.
            AVAILABLE.remove(playerId);
        }
        return changed;
    }

    /**
     * Whether this player's menu should list the stratagem.
     *
     * <p>Personal stratagems are always listed. For OBJECTIVE and SQUAD, the category is the only
     * thing this class gates, so an ordinary orbital strike is unaffected even if a publisher says
     * something odd about it.
     */
    public static boolean isListed(UUID playerId, StratagemDefinition def) {
        if (def == null) {
            return false;
        }
        if (def.category() != StratagemDefinition.Category.OBJECTIVE
                && def.category() != StratagemDefinition.Category.SQUAD) {
            return true;
        }
        if (playerId == null) {
            return false;
        }
        Set<ResourceLocation> set = AVAILABLE.get(playerId);
        return set != null && set.contains(def.id());
    }

    /** Drops a player's record. Logout, death, dimension change — anywhere their context is gone. */
    public static void forget(UUID playerId) {
        if (playerId != null) {
            AVAILABLE.remove(playerId);
            IN_PROGRESS.remove(playerId);
            PROGRESS.remove(playerId);
        }
    }

    /**
     * Records that an objective stratagem's effect started, advanced, or stopped for this player.
     *
     * <p>No change-detector return value here, unlike {@link #onAvailability}: this does not decide
     * whether to re-send a menu, it decides what the bar draws and whether an input is accepted, and
     * both of those read the current value rather than a delta.
     */
    public static void onInProgress(UUID playerId, ResourceLocation stratagemId,
                                    boolean inProgress, float progress) {
        if (playerId == null || stratagemId == null) {
            return;
        }
        // Same reasoning as `onAvailability`: no registry lookup, so this class stays pure JDK.
        if (inProgress) {
            IN_PROGRESS.computeIfAbsent(playerId, k -> new HashSet<>()).add(stratagemId);
            PROGRESS.computeIfAbsent(playerId, k -> new HashMap<>())
                    .put(stratagemId, Math.max(0.0F, Math.min(1.0F, progress)));
            return;
        }
        Set<ResourceLocation> set = IN_PROGRESS.get(playerId);
        if (set != null) {
            set.remove(stratagemId);
            if (set.isEmpty()) {
                IN_PROGRESS.remove(playerId);
            }
        }
        Map<ResourceLocation, Float> fractions = PROGRESS.get(playerId);
        if (fractions != null) {
            fractions.remove(stratagemId);
            if (fractions.isEmpty()) {
                PROGRESS.remove(playerId);
            }
        }
    }

    /**
     * How far along this stratagem's effect is, 0..1, or 0 when nothing is running.
     *
     * <p>The stratagem bar draws this in place of the input code, which is what the player sees in
     * HD2 while an upload runs. Returning 0 for "not running" rather than a sentinel keeps the
     * drawing code to one comparison.
     */
    public static float progressOf(UUID playerId, StratagemDefinition def) {
        if (playerId == null || def == null) {
            return 0.0F;
        }
        Map<ResourceLocation, Float> fractions = PROGRESS.get(playerId);
        if (fractions == null) {
            return 0.0F;
        }
        Float value = fractions.get(def.id());
        return value == null ? 0.0F : value;
    }

    /**
     * Whether this player already has the stratagem's effect running.
     *
     * <p>A stratagem that is not {@code Category.OBJECTIVE} is never "in progress" by this route —
     * the ones with a call lifecycle track themselves in {@code StratagemRuntime}, and duplicating
     * that here would be a second source of truth for the same fact.
     */
    public static boolean isInProgress(UUID playerId, StratagemDefinition def) {
        if (playerId == null || def == null
                || def.category() != StratagemDefinition.Category.OBJECTIVE) {
            return false;
        }
        Set<ResourceLocation> set = IN_PROGRESS.get(playerId);
        return set != null && set.contains(def.id());
    }

    /** Entries currently held. Asserted to return to zero by the leak check. */
    public static int trackedPlayers() {
        return AVAILABLE.size();
    }

    /** Entries currently marked in progress. Asserted to return to zero by the leak check. */
    public static int inProgressPlayers() {
        return IN_PROGRESS.size();
    }

    /** Drops everything. Server stop and the post-mission leak assertion. */
    public static void clear() {
        AVAILABLE.clear();
        IN_PROGRESS.clear();
        PROGRESS.clear();
    }
}
