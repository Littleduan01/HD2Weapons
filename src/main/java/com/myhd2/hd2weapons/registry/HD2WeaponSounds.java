package com.myhd2.hd2weapons.registry;

import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The original event ids remain valid for existing callers. All four files are now MyHD2 originals. */
public final class HD2WeaponSounds {

    public static final DeferredRegister<SoundEvent> SOUNDS =
            DeferredRegister.create(Registries.SOUND_EVENT, HD2Weapons.MOD_ID);

    private HD2WeaponSounds() {
    }

    private static final String[] ECHOES={"rock_echo","valley_echo","distant_boom"};
    public static void shell(net.minecraft.server.level.ServerLevel level,net.minecraft.world.phys.Vec3 at,
                             boolean impact) {
        String name=impact ? ECHOES[java.util.concurrent.ThreadLocalRandom.current().nextInt(3)] : "shell_pass";
        var event=SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath("myhd2audio","sfx."+name));
        level.playSound(null,at.x,at.y,at.z,net.minecraft.core.Holder.direct(event),
                net.minecraft.sounds.SoundSource.PLAYERS,impact ? 8f : 3f,1f);
    }

    private static DeferredHolder<SoundEvent, SoundEvent> register(String path) {
        return SOUNDS.register(path, () -> SoundEvent.createVariableRangeEvent(
                ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, path)));
    }

    public static void register(IEventBus modBus) {
        SOUNDS.register(modBus);
    }
}
