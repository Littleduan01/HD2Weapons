package com.myhd2.hd2weapons.ammo;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-authoritative per-player ammunition mode.
 * <p>
 * Deliberately server-side only: the client sends a "toggle" intent, the server decides
 * and echoes the result back for the HUD. A client that lies about its mode changes
 * nothing, because every damage and fuse decision is made here.
 * <p>
 * Entries are dropped when a player disconnects - the map is keyed by UUID and holds no
 * player reference, so a stale entry would otherwise outlive the session.
 */
public final class AmmoModeState {

    private static final Map<UUID, AmmoMode> MODES = new ConcurrentHashMap<>();

    /**
     * Guns that actually have selectable ammunition modes.
     * <p>
     * Sourced from the single packaged table {@code data/hd2weapons/gameplay_tables.json}
     * via {@link com.myhd2.hd2weapons.data.WeaponGameplayTables#ammoModeGunIds()} (D11=A),
     * shared with {@code HD2WeaponRegistry.supportsAmmoModes} instead of two hardcoded sets.
     */
    private static final java.util.Set<net.minecraft.resources.ResourceLocation> SUPPORTED =
            com.myhd2.hd2weapons.data.WeaponGameplayTables.ammoModeGunIds().stream()
                    .map(net.minecraft.resources.ResourceLocation::parse)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private AmmoModeState() {
    }

    /** True when this gun has selectable ammunition modes. */
    public static boolean supports(net.minecraft.resources.ResourceLocation gunId) {
        return gunId != null && SUPPORTED.contains(gunId);
    }

    /** True when the stack is a gun that has selectable ammunition modes. */
    public static boolean supportsHeld(net.minecraft.world.item.ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.getItem() instanceof com.tacz.guns.api.item.IGun gun
                && supports(gun.getGunId(stack));
    }

    /** Current mode, defaulting to {@link AmmoMode#APHE}. */
    public static AmmoMode get(UUID player) {
        if (player == null) {
            return AmmoMode.APHE;
        }
        return MODES.getOrDefault(player, AmmoMode.APHE);
    }

    /** Flips the mode and returns the new value. */
    public static AmmoMode toggle(UUID player) {
        AmmoMode next = get(player).next();
        MODES.put(player, next);
        return next;
    }

    public static void set(UUID player, AmmoMode mode) {
        if (player == null) {
            return;
        }
        if (mode == null) {
            MODES.remove(player);
        } else {
            MODES.put(player, mode);
        }
    }

    /** Called on disconnect so the map cannot grow without bound. */
    public static void forget(UUID player) {
        MODES.remove(player);
    }

    /** Test / debug helper. */
    public static int size() {
        return MODES.size();
    }
}
