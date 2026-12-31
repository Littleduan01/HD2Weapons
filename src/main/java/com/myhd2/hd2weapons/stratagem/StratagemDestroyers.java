package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Tracks the live ship for an owner within one dimension, including manually spawned ships. */
public final class StratagemDestroyers {
    private record OwnerInLevel(ResourceKey<Level> dimension, UUID owner) {}

    private static final Map<OwnerInLevel, UUID> SHIPS = new HashMap<>();

    private StratagemDestroyers() {}

    public static void onShipJoined(ServerLevel level, SuperDestroyerEntity ship) {
        if (ship.ownerId() != null) {
            OwnerInLevel key = new OwnerInLevel(level.dimension(), ship.ownerId());
            SuperDestroyerEntity current = indexedShip(level, key);
            if (current == null || !current.isMissionResident() || ship.isMissionResident()) {
                SHIPS.put(key, ship.getUUID());
            }
        }
    }

    public static void onShipLeft(ServerLevel level, SuperDestroyerEntity ship) {
        SHIPS.remove(new OwnerInLevel(level.dimension(), ship.ownerId()), ship.getUUID());
    }

    public static SuperDestroyerEntity shipOf(ServerLevel level, UUID ownerId) {
        if (ownerId == null) {
            return null;
        }
        SuperDestroyerEntity resident = MissionDestroyerPresence.residentShip(level, ownerId);
        return resident == null ? indexedShip(level, new OwnerInLevel(level.dimension(), ownerId))
                : resident;
    }

    private static SuperDestroyerEntity indexedShip(ServerLevel level, OwnerInLevel key) {
        UUID shipId = SHIPS.get(key);
        if (shipId != null && level.getEntity(shipId) instanceof SuperDestroyerEntity ship
                && !ship.isRemoved() && key.owner().equals(ship.ownerId())) {
            return ship;
        }
        return null;
    }

    public static void forgetLevel(ResourceKey<Level> level) {
        SHIPS.keySet().removeIf(key -> key.dimension().equals(level));
    }

    static void forgetMissingLevels(MinecraftServer server) {
        SHIPS.keySet().removeIf(key -> server.getLevel(key.dimension()) == null);
    }

    public static void clear(String why) {
        if (!SHIPS.isEmpty()) {
            HD2Weapons.logger().info("[HD2Weapons] super destroyer origins cleared ({} entries) - {}",
                    SHIPS.size(), why);
            SHIPS.clear();
        }
    }
}
