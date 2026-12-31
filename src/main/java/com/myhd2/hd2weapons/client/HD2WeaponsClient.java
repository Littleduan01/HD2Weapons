package com.myhd2.hd2weapons.client;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.network.ToggleAmmoModePayload;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Client-side key handling for HD2 weapons.
 * <p>
 * Lives in {@code client} and is only reached through client-only events, so the
 * dedicated server never loads it (same rule as the HD2Enemies renderers).
 * <p>
 * The key sends an INTENT, not a mode. The server owns the actual state - see
 * {@link ToggleAmmoModePayload}.
 */
@EventBusSubscriber(modid = HD2Weapons.MOD_ID, value = Dist.CLIENT)
public final class HD2WeaponsClient {

    /**
     * Default B.
     * <p>
     * Not V: TaCZ already binds several gun keys and V collided, which made the toggle
     * look broken. B is unclaimed by TaCZ and still easy to reach. Players can rebind it
     * under Controls -> MyHD2 Weapons.
     */
    public static final KeyMapping TOGGLE_AMMO = new KeyMapping(
            "key.hd2weapons.toggle_ammo",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_B,
            "key.categories.hd2weapons");

    private HD2WeaponsClient() {
    }

    /**
     * Binds the blast particle type to its provider.
     * <p>
     * Must happen on the client only - a dedicated server has no particle engine, and
     * loading this class there would crash on the first client-only reference.
     */
    @SubscribeEvent
    public static void onRegisterParticles(
            net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent event) {
        event.registerSpriteSet(com.myhd2.hd2weapons.registry.HD2WeaponParticles.BLAST.get(),
                BlastParticle.Provider::new);

        // 自发光火焰 / 余烬（凝固汽油弹地火）。两个类型共用一个粒子类，
        // 靠尺寸系数与寿命区分：火焰大而久，余烬小而短。
        event.registerSpriteSet(
                com.myhd2.hd2weapons.registry.HD2WeaponParticles.HD2_FIRE_GLOW.get(),
                sprites -> new com.myhd2.hd2weapons.client.particle.FireGlowParticle.Factory(
                        sprites, 1.0F, 22));
        event.registerSpriteSet(
                com.myhd2.hd2weapons.registry.HD2WeaponParticles.HD2_EMBER_GLOW.get(),
                sprites -> new com.myhd2.hd2weapons.client.particle.FireGlowParticle.Factory(
                        sprites, 0.55F, 14));
    }

    @SubscribeEvent
    public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(TOGGLE_AMMO);
    }

    /** release static GPU mesh VBOs on F3+T so they reload cleanly. */
    @SubscribeEvent
    public static void onClientResourceReload(
            net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(
                (net.minecraft.server.packs.resources.ResourceManagerReloadListener) resources ->
                        com.myhd2.hd2weapons.stratagem.client.MeshModel.clearCache());
    }

    /**
     * Fragments reuse the vanilla arrow renderer.
     * <p>
     * {@code ArrowRenderer} is abstract (it needs a texture), so an anonymous subclass
     * supplies the vanilla arrow texture. Combined with
     * {@code ShrapnelEntity.getDefaultPickupItem()} returning an iron nugget, a burst
     * reads as a spray of metal shards without a bespoke model.
     */
    @SubscribeEvent
    public static void onRegisterRenderers(
            net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(
                com.myhd2.hd2weapons.registry.HD2WeaponEntities.SHRAPNEL.get(),
                context -> new net.minecraft.client.renderer.entity.ArrowRenderer<
                        com.myhd2.hd2weapons.combat.ShrapnelEntity>(context) {
                    @Override
                    public net.minecraft.resources.ResourceLocation getTextureLocation(
                            com.myhd2.hd2weapons.combat.ShrapnelEntity entity) {
                        return net.minecraft.resources.ResourceLocation
                                .withDefaultNamespace("textures/entity/projectiles/arrow.png");
                    }
                });
    }

    /**
     * Drains the click queue each tick.
     * <p>
     * {@code while (consumeClick())} rather than {@code if}: a single click can queue
     * more than one press if the client tick rate dips, and dropping them would make
     * the key feel unresponsive.
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        while (TOGGLE_AMMO.consumeClick()) {
            // Only the AC-7 has alternate ammunition, so the key must be a no-op on every
            // other gun. Previously it always fired, which made the APHE/FLAK switch appear
            // on all weapons - the key uses a plain IN_GAME conflict context and the mode is
            // stored per player, so nothing else stopped it.
            if (!com.myhd2.hd2weapons.ammo.AmmoModeState
                    .supportsHeld(net.minecraft.client.Minecraft.getInstance().player == null
                            ? net.minecraft.world.item.ItemStack.EMPTY
                            : net.minecraft.client.Minecraft.getInstance().player
                                    .getMainHandItem())) {
                continue;
            }
            PacketDistributor.sendToServer(new ToggleAmmoModePayload());
        }
    }
}
