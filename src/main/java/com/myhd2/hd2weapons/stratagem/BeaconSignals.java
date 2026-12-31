package com.myhd2.hd2weapons.stratagem;

/** Shared by the held ball, thrown beacon and server-side pod guidance. */
public final class BeaconSignals {
    private BeaconSignals() {}

    public static boolean isSupportWeapon(String id) {
        return id != null && id.startsWith("hd2weapons:support_");
    }

    public static boolean isEquipmentPod(String id) {
        return "hd2weapons:bp6_hive".equals(id) || isSupportWeapon(id);
    }

    public static boolean isBlueBall(String id) {
        return "hd2weapons:reinforce".equals(id) || isEquipmentPod(id);
    }
}
