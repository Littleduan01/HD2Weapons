package com.myhd2.hd2weapons.combat;

import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.function.Consumer;

/**
 * Versioned optional server->client visual payload for plasma & laser weapon beams/impacts.
 * Fixed 47 bytes, bounded broadcast radius, zero server-side client class references.
 */
public record EnergyWeaponVfxPayload(
        byte version,
        byte kindOrd,
        int shooterId,
        float startX, float startY, float startZ,
        float hitX, float hitY, float hitZ,
        float normX, float normY, float normZ,
        byte flags,
        int seed
) implements CustomPacketPayload {

    public static final byte VERSION = 1;
    public static final byte FLAG_ENTITY_HIT = 1;
    public static final byte FLAG_BLOCK_HIT = 2;
    private static final double BROADCAST_RANGE_SQR = 256.0D * 256.0D;

    public static final CustomPacketPayload.Type<EnergyWeaponVfxPayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "energy_vfx"));

    public static final StreamCodec<FriendlyByteBuf, EnergyWeaponVfxPayload> CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeByte(p.version);
                        buf.writeByte(p.kindOrd);
                        buf.writeInt(p.shooterId);
                        buf.writeFloat(p.startX);
                        buf.writeFloat(p.startY);
                        buf.writeFloat(p.startZ);
                        buf.writeFloat(p.hitX);
                        buf.writeFloat(p.hitY);
                        buf.writeFloat(p.hitZ);
                        buf.writeFloat(p.normX);
                        buf.writeFloat(p.normY);
                        buf.writeFloat(p.normZ);
                        buf.writeByte(p.flags);
                        buf.writeInt(p.seed);
                    },
                    buf -> new EnergyWeaponVfxPayload(
                            buf.readByte(),
                            buf.readByte(),
                            buf.readInt(),
                            buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readByte(),
                            buf.readInt()
                    ));

    public boolean entityHit() {
        return (flags & FLAG_ENTITY_HIT) != 0;
    }

    public boolean blockHit() {
        return (flags & FLAG_BLOCK_HIT) != 0;
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Client handler sink registered on Dist.CLIENT so dedicated servers never touch client classes. */
    public static volatile Consumer<EnergyWeaponVfxPayload> clientHandler;

    public static void handle(EnergyWeaponVfxPayload payload, IPayloadContext context) {
        if (payload.version != VERSION) return;
        if (EnergyWeaponKind.byOrdinal(payload.kindOrd) == null) return;
        if (!Float.isFinite(payload.startX) || !Float.isFinite(payload.startY) || !Float.isFinite(payload.startZ)
                || !Float.isFinite(payload.hitX) || !Float.isFinite(payload.hitY) || !Float.isFinite(payload.hitZ)
                || !Float.isFinite(payload.normX) || !Float.isFinite(payload.normY) || !Float.isFinite(payload.normZ)) {
            return;
        }
        Consumer<EnergyWeaponVfxPayload> handler = clientHandler;
        if (handler != null) {
            context.enqueueWork(() -> handler.accept(payload));
        }
    }

    public static void sendToLevel(ServerLevel level, EnergyWeaponKind kind, int shooterId,
                                   Vec3 start, Vec3 hit, Vec3 normal, byte flags, int seed) {
        if (level == null || kind == null || start == null || hit == null) return;
        Vec3 n = (normal == null || normal.lengthSqr() < 1.0E-6D)
                ? new Vec3(0.0D, 1.0D, 0.0D) : normal.normalize();
        var payload = new EnergyWeaponVfxPayload(
                VERSION,
                (byte) kind.ordinal(),
                shooterId,
                (float) start.x, (float) start.y, (float) start.z,
                (float) hit.x, (float) hit.y, (float) hit.z,
                (float) n.x, (float) n.y, (float) n.z,
                flags,
                seed
        );
        var packet = new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(payload);
        for (ServerPlayer player : level.players()) {
            if (player.connection == null || !player.connection.isAcceptingMessages()) continue;
            if (player.getId() != shooterId
                    && player.distanceToSqr(hit.x, hit.y, hit.z) > BROADCAST_RANGE_SQR
                    && player.distanceToSqr(start.x, start.y, start.z) > BROADCAST_RANGE_SQR) {
                continue;
            }
            try {
                if (player.connection.hasChannel(TYPE)) {
                    player.connection.send(packet);
                }
            } catch (Throwable ignored) {
                // Clients without optional channel simply ignore.
            }
        }
    }

    @EventBusSubscriber(modid = HD2Weapons.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Registration {
        private Registration() {}

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            event.registrar("hd2_energy_vfx_1").optional()
                    .playToClient(TYPE, CODEC, EnergyWeaponVfxPayload::handle);
        }
    }
}
