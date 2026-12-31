package com.myhd2.hd2weapons.combat;

/**
 * Marker for entities that handle their own HD2 damage pipeline.
 * <p>
 * Implemented by HD2Enemies (Terminid) entities. When the gun hurt event fires
 * for such an entity, HD2Weapons steps aside and lets the owning mod apply
 * penetration against its own armour model and body parts.
 * <p>
 * This keeps the dependency one-way: HD2Enemies -> HD2Weapons, never the
 * reverse. HD2Weapons only knows this interface, not the entity classes.
 */
public interface HD2ExternalTarget {
}
