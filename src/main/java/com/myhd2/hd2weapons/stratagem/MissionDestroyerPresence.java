package com.myhd2.hd2weapons.stratagem;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One stationary, owner-bound super destroyer per mission participant. */
public final class MissionDestroyerPresence {
    private static final String MISSION_WORLD_PREFIX = "mission_";
    private static final int TICK_INTERVAL = 40;
    private static final int INITIAL_DROP_DEFER_TICKS = 100; // Defer force-load tickets until ~5s after mission entry
    private static final int FORMATION_WIDTH = 5;
    private static final int MAX_RESIDENT_SHIPS = FORMATION_WIDTH * FORMATION_WIDTH;
    // Each hull is 50 blocks long. Leave 46 blocks between neighboring hulls end to end.
    private static final int SLOT_SPACING = 96;
    private static final float FORMATION_YAW = 0.0F;
    // Distance 2 gives the ticket chunk ENTITY_TICKING status, including the cannon exit.
    private static final int TICKET_DISTANCE = 2;
    private static final TicketType<UUID> SHIP_TICKET =
            TicketType.create("hd2_mission_destroyer", UUID::compareTo);
    private static final Map<ResourceKey<Level>, Fleet> FLEETS = new HashMap<>();

    private MissionDestroyerPresence() {}

    private static final class Fleet {
        private final Vec3 origin;
        private final long activateAtTick;
        private final Map<UUID, Resident> residents = new HashMap<>();
        private boolean capacityLogged;

        private Fleet(Vec3 origin, long activateAtTick) {
            this.origin = origin;
            this.activateAtTick = activateAtTick;
        }
    }

    private static final class Resident {
        private final Vec3 anchor;
        private final Set<ChunkPos> chunks = new HashSet<>();
        private UUID shipId;
        private boolean manuallyRemoved;

        private Resident(Vec3 anchor) {
            this.anchor = anchor;
        }
    }

    public static void onPlayerEnteredWorld(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        if (isMissionWorld(level)) {
            ensurePlayerShip(level, player);
        }
    }

    public static void onPlayerChangedDimension(ServerPlayer player, ResourceKey<Level> to) {
        if (player.serverLevel().dimension().equals(to)) {
            onPlayerEnteredWorld(player);
        }
    }

    /** A disconnect or respawn does not change the owner, slot, or tickets. */
    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % TICK_INTERVAL != 0) {
            return;
        }
        FLEETS.keySet().removeIf(key -> server.getLevel(key) == null);
        StratagemDestroyers.forgetMissingLevels(server);
        for (ServerLevel level : server.getAllLevels()) {
            if (!isMissionWorld(level)) {
                continue;
            }
            for (ServerPlayer player : level.players()) {
                ensurePlayerShip(level, player);
            }
            Fleet fleet = FLEETS.get(level.dimension());
            if (fleet != null && level.getGameTime() >= fleet.activateAtTick) {
                fleet.residents.forEach((ownerId, resident) -> ensureShip(level, ownerId, resident));
            }
        }
    }

    public static SuperDestroyerEntity residentShip(ServerLevel level, UUID ownerId) {
        Fleet fleet = FLEETS.get(level.dimension());
        Resident resident = fleet == null ? null : fleet.residents.get(ownerId);
        if (resident != null && resident.shipId != null
                && level.getEntity(resident.shipId) instanceof SuperDestroyerEntity ship
                && !ship.isRemoved() && ownerId.equals(ship.ownerId())) {
            return ship;
        }
        return null;
    }

    static Vec3 plannedOrigin(ServerLevel level, UUID ownerId) {
        Fleet fleet = FLEETS.get(level.dimension());
        Resident resident = fleet == null ? null : fleet.residents.get(ownerId);
        return resident == null || resident.manuallyRemoved ? null
                : SuperDestroyerEntity.cannonAt(resident.anchor, FORMATION_YAW);
    }

    static boolean awaitingMuzzle(ServerLevel level, UUID ownerId) {
        if (!isMissionWorld(level)) return false;
        SuperDestroyerEntity ship = residentShip(level, ownerId);
        return ship == null || !canSpawnEntity(level, BlockPos.containing(ship.cannonPosition()));
    }

    public static void onShipLeftWorld(ServerLevel level, SuperDestroyerEntity ship) {
        Fleet fleet = FLEETS.get(level.dimension());
        UUID ownerId = ship.ownerId();
        Resident resident = fleet == null ? null : fleet.residents.get(ownerId);
        Entity.RemovalReason reason = ship.getRemovalReason();
        if (resident != null && ship.getUUID().equals(resident.shipId)
                && reason != null && reason.shouldDestroy()) {
            resident.shipId = null;
            resident.manuallyRemoved = true;
            releaseTickets(level, ownerId, resident);
        }
    }

    public static void onLevelUnload(ServerLevel level) {
        Fleet fleet = FLEETS.remove(level.dimension());
        if (fleet != null) {
            fleet.residents.forEach((ownerId, resident) -> releaseTickets(level, ownerId, resident));
        }
        StratagemDestroyers.forgetLevel(level.dimension());
    }

    public static void clear(MinecraftServer server) {
        for (ResourceKey<Level> key : Set.copyOf(FLEETS.keySet())) {
            ServerLevel level = server.getLevel(key);
            if (level != null) {
                onLevelUnload(level);
            }
        }
        FLEETS.clear();
    }

    static boolean isMissionWorld(ServerLevel level) {
        String path = level.dimension().location().getPath();
        int slash = path.lastIndexOf('/');
        return path.substring(slash + 1).startsWith(MISSION_WORLD_PREFIX);
    }

    private static void ensurePlayerShip(ServerLevel level, ServerPlayer player) {
        Fleet fleet = FLEETS.computeIfAbsent(level.dimension(), ignored -> createFleet(level, player));
        UUID ownerId = player.getUUID();
        Resident resident = fleet.residents.get(ownerId);
        if (resident == null) {
            resident = allocateSlot(level, fleet);
            if (resident == null) {
                return;
            }
            fleet.residents.put(ownerId, resident);
        }
        if (level.getGameTime() >= fleet.activateAtTick) {
            ensureShip(level, ownerId, resident);
        }
    }

    private static Fleet createFleet(ServerLevel level, ServerPlayer firstPlayer) {
        // Anchor overhead formation above the player's actual drop zone (already pre-warmed)
        // instead of a potentially distant shared world spawn, and defer ticket creation until after landing.
        BlockPos anchorPos = firstPlayer != null ? firstPlayer.blockPosition() : level.getSharedSpawnPos();
        double skyY = Math.clamp(anchorPos.getY() + SuperDestroyerEntity.DEFAULT_ALTITUDE,
                level.getMinBuildHeight() + 8.0D, level.getMaxBuildHeight() - 8.0D);
        return new Fleet(new Vec3(anchorPos.getX() + 0.5D, skyY, anchorPos.getZ() + 0.5D),
                level.getGameTime() + INITIAL_DROP_DEFER_TICKS);
    }

    private static Resident allocateSlot(ServerLevel level, Fleet fleet) {
        if (fleet.residents.size() >= MAX_RESIDENT_SHIPS) {
            if (!fleet.capacityLogged) {
                fleet.capacityLogged = true;
                HD2Weapons.logger().warn("[HD2Weapons] mission super destroyer capacity reached in {}",
                        level.dimension().location());
            }
            return null;
        }
        for (int index = 0; index < MAX_RESIDENT_SHIPS; index++) {
            int x = formationOffset(index % FORMATION_WIDTH) * SLOT_SPACING;
            int z = formationOffset(index / FORMATION_WIDTH) * SLOT_SPACING;
            Vec3 anchor = fleet.origin.add(x, 0, z);
            if (level.getWorldBorder().isWithinBounds(BlockPos.containing(anchor))
                    && fleet.residents.values().stream().noneMatch(slot -> slot.anchor.equals(anchor))) {
                return new Resident(anchor);
            }
        }
        return null;
    }

    private static int formationOffset(int index) {
        return index % 2 == 0 ? -index / 2 : (index + 1) / 2;
    }

    private static void ensureShip(ServerLevel level, UUID ownerId, Resident resident) {
        if (residentShip(level, ownerId) != null) {
            return;
        }
        SuperDestroyerEntity existing = StratagemDestroyers.shipOf(level, ownerId);
        if (resident.manuallyRemoved && existing == null) {
            return;
        }

        BlockPos anchor = BlockPos.containing(resident.anchor);
        BlockPos muzzle = BlockPos.containing(SuperDestroyerEntity.cannonAt(resident.anchor, FORMATION_YAW));
        keepChunk(level, ownerId, resident, new ChunkPos(anchor));
        keepChunk(level, ownerId, resident, new ChunkPos(muzzle));
        // Region tickets load asynchronously. The hull and muzzle must both be able to host an
        // entity before the ship can accept its first shot.
        if (!canSpawnEntity(level, anchor) || !canSpawnEntity(level, muzzle)) {
            return;
        }

        SuperDestroyerEntity ship = existing;
        if (ship == null) {
            ship = SuperDestroyerEntity.summonResident(level, ownerId, resident.anchor, FORMATION_YAW);
        } else {
            ship.anchorAsResident(resident.anchor, FORMATION_YAW);
        }
        if (ship != null) {
            resident.shipId = ship.getUUID();
            resident.manuallyRemoved = false;
        }
    }

    private static boolean canSpawnEntity(ServerLevel level, BlockPos position) {
        return level.areEntitiesLoaded(ChunkPos.asLong(position))
                && level.isPositionEntityTicking(position);
    }

    private static void keepChunk(ServerLevel level, UUID ownerId, Resident resident, ChunkPos chunk) {
        if (resident.chunks.add(chunk)) {
            level.getChunkSource().addRegionTicket(SHIP_TICKET, chunk, TICKET_DISTANCE, ownerId, true);
        }
    }

    private static void releaseTickets(ServerLevel level, UUID ownerId, Resident resident) {
        for (ChunkPos chunk : resident.chunks) {
            level.getChunkSource().removeRegionTicket(SHIP_TICKET, chunk, TICKET_DISTANCE, ownerId, true);
        }
        resident.chunks.clear();
    }
}
