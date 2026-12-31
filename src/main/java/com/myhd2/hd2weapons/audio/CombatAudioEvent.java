package com.myhd2.hd2weapons.audio;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.Event;

/**
 * Lightweight server-side event posted by HD2Enemies when squad combat state shifts.
 * Lives in HD2Weapons so HD2Enemies and HD2Mission stay decoupled (one-way dependency graph).
 */
public final class CombatAudioEvent extends Event {
    public enum Kind {
        ALERT,
        COMBAT,
        BREACH,
        CALM,
        // Level-wide status, independent of one-shot sound cues and combat music.
        INVASION_ACTIVE,
        INVASION_ENDED
    }

    private final ServerLevel level;
    private final Kind kind;
    private final Vec3 origin;
    private final boolean triggerCue;

    public CombatAudioEvent(ServerLevel level, Kind kind, Vec3 origin, boolean triggerCue) {
        this.level = level;
        this.kind = kind;
        this.origin = origin == null ? Vec3.ZERO : origin;
        this.triggerCue = triggerCue;
    }

    public ServerLevel level() { return level; }
    public Kind kind() { return kind; }
    public Vec3 origin() { return origin; }
    public boolean triggerCue() { return triggerCue; }
}
