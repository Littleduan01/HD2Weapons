package com.myhd2.hd2weapons.combat;

import net.minecraft.server.level.ServerPlayer;
import java.util.function.Predicate;

/** One optional mission-owned query, so staging players never become encounter anchors. */
public final class DeploymentStatus {
    private static volatile Predicate<ServerPlayer> inserting = ignored -> false;
    private DeploymentStatus() {}
    public static void install(Predicate<ServerPlayer> query) { inserting = query; }
    public static boolean available(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator() && !inserting.test(player);
    }
}
