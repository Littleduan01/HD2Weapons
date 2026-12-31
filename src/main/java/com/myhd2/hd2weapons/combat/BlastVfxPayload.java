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

import java.util.concurrent.atomic.AtomicLong;

/**
 * Versioned, bounded server->client explosion visual payload.
 * Carries BOTH authoritative {@code innerRadius} (full damage + full AP core) and
 * {@code outerRadius} (linear falloff to zero), plus separate projectile {@code flightDir}
 * (for directional HEAT shaped-charge jets) and {@code surfaceNormal} (for ground/wall shockwaves).
 */
public record BlastVfxPayload(
        byte version,
        long eventId,
        byte presetOrd,
        float x, float y, float z,
        float innerRadius,
        float outerRadius,
        float dirX, float dirY, float dirZ,
        float normX, float normY, float normZ,
        byte flags,
        int seed
) implements CustomPacketPayload {

    public static final byte VERSION = 2;
    public static final byte FLAG_AIRBURST = 1;
    public static final byte FLAG_ENTITY_HIT = 2;
    public static final byte FLAG_WALL_HIT = 4;
    public static final byte FLAG_UNDERWATER = 8;

    private static final AtomicLong NEXT_EVENT_ID = new AtomicLong(1L);

    public static final CustomPacketPayload.Type<BlastVfxPayload> TYPE =
            new CustomPacketPayload.Type<>(
                    ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "blast_vfx"));

    public static final StreamCodec<FriendlyByteBuf, BlastVfxPayload> CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeByte(p.version);
                        buf.writeLong(p.eventId);
                        buf.writeByte(p.presetOrd);
                        buf.writeFloat(p.x);
                        buf.writeFloat(p.y);
                        buf.writeFloat(p.z);
                        buf.writeFloat(p.innerRadius);
                        buf.writeFloat(p.outerRadius);
                        buf.writeFloat(p.dirX);
                        buf.writeFloat(p.dirY);
                        buf.writeFloat(p.dirZ);
                        buf.writeFloat(p.normX);
                        buf.writeFloat(p.normY);
                        buf.writeFloat(p.normZ);
                        buf.writeByte(p.flags);
                        buf.writeInt(p.seed);
                    },
                    buf -> new BlastVfxPayload(
                            buf.readByte(),
                            buf.readLong(),
                            buf.readByte(),
                            buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readFloat(),
                            buf.readFloat(),
                            buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readByte(),
                            buf.readInt()
                    ));

    /** Back-compat alias for outer damage radius. */
    public float radius() {
        return outerRadius;
    }

    public static long nextEventId() {
        return NEXT_EVENT_ID.getAndIncrement();
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Optional client sink installed by BlastVfxClient on Dist.CLIENT so server never loads client classes. */
    public static volatile java.util.function.Consumer<BlastVfxPayload> clientHandler;

    public static void handle(BlastVfxPayload payload, IPayloadContext context) {
        if (payload.version != VERSION) return;
        if (!Float.isFinite(payload.x) || !Float.isFinite(payload.y) || !Float.isFinite(payload.z)
                || !Float.isFinite(payload.innerRadius) || !Float.isFinite(payload.outerRadius)) {
            return;
        }
        var handler = clientHandler;
        if (handler != null) {
            context.enqueueWork(() -> handler.accept(payload));
        }
    }

    /**
     * Broadcasts one bounded visual event with exact inner & outer damage radii to every player
     * in the level. Kept as the sole {@code sendToLevel} method (no overload) so external mixins
     * redirecting {@code hasChannel} inside {@code sendToLevel} bind unambiguously.
     */
    public static void sendToLevel(ServerLevel level, long eventId, BlastPreset preset,
                                   Vec3 pos, float innerRadius, float outerRadius,
                                   Vec3 flightDir, Vec3 surfaceNormal, byte flags, int seed) {
        if (level == null || preset == null || pos == null) return;
        float clampedOuter = Math.max(0.5F, Math.min(48.0F, outerRadius));
        float clampedInner = innerRadius > 0.0F
                ? Math.max(0.25F, Math.min(clampedOuter, innerRadius))
                : clampedOuter * 0.5F;
        Vec3 fDir = (flightDir == null || flightDir.lengthSqr() < 1.0E-6D)
                ? new Vec3(0.0D, -1.0D, 0.0D) : flightDir.normalize();
        Vec3 sNorm = (surfaceNormal == null || surfaceNormal.lengthSqr() < 1.0E-6D)
                ? new Vec3(0.0D, 1.0D, 0.0D) : surfaceNormal.normalize();
        var payload = new BlastVfxPayload(
                VERSION,
                eventId,
                (byte) preset.ordinal(),
                (float) pos.x, (float) pos.y, (float) pos.z,
                clampedInner,
                clampedOuter,
                (float) fDir.x, (float) fDir.y, (float) fDir.z,
                (float) sNorm.x, (float) sNorm.y, (float) sNorm.z,
                flags,
                seed
        );
        var packet = new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(payload);
        for (ServerPlayer player : level.players()) {
            // 320-block visual radius cull (shader fades out 260-400 blocks).
            if (player.distanceToSqr(pos.x, pos.y, pos.z) > 320.0D * 320.0D) continue;
            if (player.connection != null && player.connection.isAcceptingMessages()) {
                try {
                    if (player.connection.hasChannel(TYPE)) {
                        player.connection.send(packet);
                    }
                } catch (Throwable ignored) {
                    // Older client without optional channel falls back cleanly.
                }
            }
        }
    }

    @EventBusSubscriber(modid = HD2Weapons.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
    public static final class Registration {
        private Registration() {}

        @SubscribeEvent
        public static void register(RegisterPayloadHandlersEvent event) {
            event.registrar("hd2_blast_vfx_2").optional()
                    .playToClient(TYPE, CODEC, BlastVfxPayload::handle);
        }
    }
}
