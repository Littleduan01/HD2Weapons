package com.myhd2.hd2weapons.stratagem;

import net.minecraft.world.phys.Vec3;
import javax.annotation.Nullable;

/** Optional landing surface implemented by the carrier mod. All queries run on the server. */
public interface BeaconSurface {
    /** Local deck coordinates and the first point of contact along the thrown segment. */
    record Anchor(double x, double z, double fraction) {}

    @Nullable Anchor hd2$catchBeacon(Vec3 start, Vec3 end);
    @Nullable Vec3 hd2$beaconPoint(Anchor anchor);

    /** A vertical pod may strike a raised back above its ground-level landing envelope. */
    record PodContact(net.minecraft.world.entity.Entity part, Vec3 point) {}
    @Nullable PodContact hd2$podContact(Vec3 column);
}
