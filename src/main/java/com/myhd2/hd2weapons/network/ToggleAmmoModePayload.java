package com.myhd2.hd2weapons.network;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.ammo.AmmoMode;
import com.myhd2.hd2weapons.ammo.AmmoModeState;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Client -> server: "the player pressed the ammo-mode key".
 * <p>
 * Carries no payload. The client does not say what to switch TO - it only reports the
 * intent. The server reads its own state, flips it, and tells the player the result.
 * That way a modified client cannot set an arbitrary mode.
 */
public record ToggleAmmoModePayload() implements CustomPacketPayload {

    public static final Type<ToggleAmmoModePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, "toggle_ammo_mode"));

    /** Unit codec: the packet has no fields, so it is a single shared instance. */
    public static final StreamCodec<ByteBuf, ToggleAmmoModePayload> CODEC =
            StreamCodec.unit(new ToggleAmmoModePayload());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * Registers the payload.
     * <p>
     * {@code playToServer} only - the server answers with an action bar message rather
     * than a packet, so there is no return channel to keep in sync.
     */
    public static void register(
            net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent event) {
        event.registrar("1").playToServer(TYPE, CODEC, ToggleAmmoModePayload::handle);
    }

    /**
     * Server-side handling.
     * <p>
     * Runs on the main thread via {@code enqueueWork} - the network thread must never
     * touch player state or send messages directly.
     */
    public static void handle(ToggleAmmoModePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            // Second gate, server side: a modified client could send this at any time, and
            // toggling the mode while holding an unrelated gun would silently change the
            // AC-7's behaviour the next time it is drawn.
            if (!AmmoModeState.supportsHeld(player.getMainHandItem())) {
                return;
            }
            AmmoMode mode = AmmoModeState.toggle(player.getUUID());
            HD2Weapons.logger().info("[HD2Weapons] {} ammo mode -> {}",
                    player.getName().getString(), mode);
            // Action bar, not chat: this is a fast, repeated action and should not
            // spam the chat log.
            player.displayClientMessage(
                    Component.translatable("hd2weapons.ammo.switched",
                            Component.translatable(mode.translationKey())),
                    true);
        });
    }
}
