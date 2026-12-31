package com.myhd2.hd2weapons.command;

import com.myhd2.hd2weapons.combat.BlastEntity;
import com.myhd2.hd2weapons.data.HD2WeaponDefinition;
import com.myhd2.hd2weapons.data.HD2WeaponRegistry;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ReloadState;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.nbt.GunItemDataAccessor;
import com.tacz.guns.item.MagazineItem;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import com.tacz.guns.util.AttachmentDataUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

import java.util.List;
import java.util.Locale;

/**
 * {@code /hd2weapon} - TaCZ runtime inspection plus HD2 balance tuning.
 * <p>
 * Subcommands:
 * <ul>
 *   <li>{@code debug} - prove the TaCZ runtime API is reachable (any player)</li>
 *   <li>{@code ammo [aphe|flak]} - AC-7 ammunition mode</li>
 *   <li>{@code hand} - HD2 numbers for the held gun (any player)</li>
 *   <li>{@code list [filter]} - every known gun and its HD2 numbers</li>
 *   <li>{@code set <gun> <pen|damage|durable|stagger> <value>} - op only; applies
 *       immediately and is written to {@code config/hd2weapons/weapons/} so it
 *       survives a restart</li>
 *   <li>{@code reload} - op only; re-reads that folder</li>
 * </ul>
 * Output happens only when the command runs - never per tick.
 */
public final class Hd2WeaponCommand {

    private Hd2WeaponCommand() {
    }

    /** Op level needed to change balance values. */
    private static final int TUNE_PERMISSION = 2;

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("hd2weapon")
                .requires(source -> source.hasPermission(0))
                .then(Commands.literal("debug").executes(context -> {
                    if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
                        context.getSource().sendFailure(Component.literal("player only"));
                        return 0;
                    }
                    dump(player);
                    return 1;
                }))
                // Ammo mode is normally toggled with a key, but a command makes it
                // testable without depending on a keybind that may collide with TaCZ's.
                .then(Commands.literal("ammo")
                        .executes(Hd2WeaponCommand::showAmmo)
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    builder.suggest("aphe");
                                    builder.suggest("flak");
                                    return builder.buildFuture();
                                })
                                .executes(Hd2WeaponCommand::setAmmo)))
                .then(Commands.literal("hand").executes(Hd2WeaponCommand::hand))
                .then(Commands.literal("magazine")
                        .executes(context -> giveMagazine(context, 1))
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 64))
                                .executes(context -> giveMagazine(context,
                                        IntegerArgumentType.getInteger(context, "count")))))
                .then(Commands.literal("list")
                        .executes(context -> list(context, null))
                        .then(Commands.argument("filter", StringArgumentType.word())
                                .executes(context -> list(context,
                                        StringArgumentType.getString(context, "filter")))))
                .then(Commands.literal("set")
                        .requires(source -> source.hasPermission(TUNE_PERMISSION))
                        .then(Commands.argument("gun", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    HD2WeaponRegistry.all().forEach(
                                            d -> builder.suggest(d.gunId().getPath()));
                                    return builder.buildFuture();
                                })
                                .then(Commands.argument("field", StringArgumentType.word())
                                        .suggests((context, builder) -> {
                                            builder.suggest("pen");
                                            builder.suggest("damage");
                                            builder.suggest("durable");
                                            builder.suggest("stagger");
                                            builder.suggest("explosion");
                                            builder.suggest("radius");
                                            return builder.buildFuture();
                                        })
                                        .then(Commands.argument("value", DoubleArgumentType.doubleArg(0.0D))
                                                .executes(Hd2WeaponCommand::set)))))
                .then(Commands.literal("reload")
                        .requires(source -> source.hasPermission(TUNE_PERMISSION))
                        .executes(Hd2WeaponCommand::reload))
                .then(Commands.literal("reset")
                        .requires(source -> source.hasPermission(TUNE_PERMISSION))
                        .executes(context -> resetOverlay(context, "all"))
                        .then(Commands.argument("gun", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    builder.suggest("all");
                                    HD2WeaponRegistry.all().forEach(
                                            d -> builder.suggest(d.gunId().getPath()));
                                    return builder.buildFuture();
                                })
                                .executes(context -> resetOverlay(context,
                                        StringArgumentType.getString(context, "gun"))))));
    }

    // ------------------------------------------------------------------ magazine

    /**
     * Hand out magazines for the gun currently in hand.
     * <p>
     * A magazine is bound to exactly one gun, so the gun has to be in hand: that is
     * what decides which magazine gets produced. This is the testing path until the
     * pack ships proper crafting recipes.
     */
    private static int giveMagazine(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context, int count) {
        if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
            context.getSource().sendFailure(Component.literal("player only"));
            return 0;
        }
        ItemStack held = player.getMainHandItem();
        IGun iGun = IGun.getIGunOrNull(held);
        if (iGun == null) {
            send(player, "§c[HD2Weapons] 主手不是 TaCZ 枪械，无法判断要发哪种弹夹");
            return 0;
        }
        ResourceLocation gunId = iGun.getGunId(held);
        ItemStack magazine = MagazineItem.create(gunId, count);
        if (!player.getInventory().add(magazine)) {
            player.drop(magazine, false);
        }
        send(player, "§6[HD2Weapons] §f" + count + " × 弹夹 §7(" + gunId + ")");
        return 1;
    }

    // ------------------------------------------------------------------ ammo mode

    private static int showAmmo(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
            context.getSource().sendFailure(Component.literal("player only"));
            return 0;
        }
        send(player, "§6[HD2Weapons] Ammo mode: §f"
                + com.myhd2.hd2weapons.ammo.AmmoModeState.get(player.getUUID()));
        return 1;
    }

    private static int setAmmo(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
            context.getSource().sendFailure(Component.literal("player only"));
            return 0;
        }
        String raw = StringArgumentType.getString(context, "mode");
        com.myhd2.hd2weapons.ammo.AmmoMode mode;
        try {
            mode = com.myhd2.hd2weapons.ammo.AmmoMode.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            context.getSource().sendFailure(Component.literal("unknown mode: " + raw));
            return 0;
        }
        com.myhd2.hd2weapons.ammo.AmmoModeState.set(player.getUUID(), mode);
        send(player, "§6[HD2Weapons] Ammo mode set to §f" + mode);
        return 1;
    }

    // ------------------------------------------------------------------ inspection

    /** HD2 numbers for the held gun - the fast path while tuning. */
    private static int hand(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        if (!(context.getSource().getEntity() instanceof ServerPlayer player)) {
            context.getSource().sendFailure(Component.literal("player only"));
            return 0;
        }
        ItemStack stack = player.getMainHandItem();
        ResourceLocation gunId = gunIdOf(stack);
        HD2WeaponDefinition def = gunId == null ? null : HD2WeaponRegistry.get(gunId).orElse(null);
        if (def == null) {
            send(player, "§6[HD2Weapons] Held item has no HD2 metadata (§f"
                    + (gunId == null ? "not a gun" : gunId.toString()) + "§6)");
            return 0;
        }
        send(player, String.format("§6[HD2Weapons] %s §7(%s)", slotLabel(def), def.gunId()));
        send(player, String.format("  §7PEN §f%d   §7STD §f%.2f   §7DUR §f%.2f",
                def.penetration(), def.standardDamage(), def.durableDamage()));
        send(player, "  §7Impact explosion: §f" + (def.explodesOnImpact()
                ? String.format("STD/DUR %.0f/%.0f AP%d @ %.1f blocks", def.impactExplosionDamage(),
                        def.impactExplosionDamage(), def.explosionPenetration() > 0
                                ? def.explosionPenetration() : BlastEntity.DEFAULT_PENETRATION,
                        def.impactExplosionRadius())
                : "none (pure kinetic)"));
        send(player, "  §7Source: §f" + (def.hd2Source().isBlank() ? "-" : def.hd2Source()));
        sendHandling(player, stack, def.gunId());
        return 1;
    }

    /**
     * Print how the held gun handles: where its HD2 ergonomics lands on the aim-time curve,
     * and which reload path it takes.
     * <p>
     * The reload lines are not decoration. 36 of the 47 guns hand reload over to a lua script,
     * so reading only the Java side misses the whole path - putting the script name on screen
     * is what stops that mistake from happening twice.
     */
    private static void sendHandling(ServerPlayer player, ItemStack stack, ResourceLocation gunId) {
        TimelessAPI.getCommonGunIndex(gunId).ifPresentOrElse(index -> {
            GunData data = index.getGunData();
            float ergonomics = data.getErgonomics();
            if (ergonomics < 0f) {
                send(player, String.format("  §7Ergonomics §8(未设置) §7→ 抬枪 §f%.3fs", data.getAimTime()));
            } else {
                send(player, String.format("  §7Ergonomics §e%.0f §7→ §f×%.2f §7→ 抬枪 §f%.3fs",
                        ergonomics, data.getErgonomicsFactor(), data.getAimTime()));
            }
            send(player, String.format("  §7Reload §f%s   §7容量 §f%d",
                    data.getReloadData().getType().name().toLowerCase(Locale.ROOT),
                    AttachmentDataUtils.getAmmoCountWithAttachment(stack, data)));
            ResourceLocation script = data.getScript();
            send(player, "  §7Script " + (script == null
                    ? "§8(无 - 走 Java 默认换弹)"
                    : "§c" + script + " §7(换弹被脚本接管)"));
        }, () -> send(player, "  §8(取不到 gun index - TaCZ 还没加载这把枪)"));
    }

    private static String slotLabel(HD2WeaponDefinition def) {
        String slot = def.weaponSlot().label;
        return slot.isEmpty() ? def.label() : "[" + slot + "] " + def.label();
    }

    private static int list(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context,
                            String filter) {
        List<HD2WeaponDefinition> all = HD2WeaponRegistry.all();
        String needle = filter == null ? null : filter.toLowerCase(Locale.ROOT);
        int shown = 0;
        send(context.getSource(), "§6[HD2Weapons] " + all.size() + " HD2 weapon definition(s)");
        send(context.getSource(), "§7  gun            pen    std    dur    exp   name");
        for (HD2WeaponDefinition def : all) {
            if (needle != null
                    && !def.gunId().toString().toLowerCase(Locale.ROOT).contains(needle)
                    && !slotLabel(def).toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            send(context.getSource(), String.format("§f  %-14s §e%3d §f%7.2f %7.2f %6s §7%s",
                    def.gunId().getPath(), def.penetration(), def.standardDamage(),
                    def.durableDamage(),
                    def.explodesOnImpact()
                            ? String.format("%.0f", def.impactExplosionDamage()) : "-",
                    slotLabel(def)));
            shown++;
        }
        if (shown == 0) {
            send(context.getSource(), "§7  (no match)");
        }
        return shown;
    }

    // ------------------------------------------------------------------ tuning

    private static int set(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        String gunRaw = StringArgumentType.getString(context, "gun");
        String field = StringArgumentType.getString(context, "field").toLowerCase(Locale.ROOT);
        double value = DoubleArgumentType.getDouble(context, "value");

        HD2WeaponDefinition def = HD2WeaponRegistry.find(gunRaw).orElse(null);
        if (def == null) {
            context.getSource().sendFailure(Component.literal(
                    "unknown gun: " + gunRaw + " (try /hd2weapon list)"));
            return 0;
        }

        HD2WeaponDefinition updated;
        switch (field) {
            case "pen", "penetration", "ap" -> updated = def.withPenetration((int) Math.round(value));
            case "damage", "std", "standard" -> updated = def.withStandardDamage((float) value);
            case "durable", "dur" -> updated = def.withDurableDamage((float) value);
            case "stagger" -> updated = def.withStagger((float) value);
            // The shell's second damage component (AC-7 150, CB-9 350). Setting the
            // damage to 0 turns the round back into a pure kinetic impact.
            case "explosion", "exp" ->
                    updated = def.withImpactExplosion((float) value, def.impactExplosionRadius());
            case "expradius", "radius" ->
                    updated = def.withImpactExplosion(def.impactExplosionDamage(), (float) value);
            default -> {
                context.getSource().sendFailure(Component.literal(
                        "unknown field: " + field
                                + " (pen | damage | durable | stagger | explosion | radius)"));
                return 0;
            }
        }

        // Live first: the very next hit uses the new value even if the disk write fails.
        HD2WeaponRegistry.override(updated);
        boolean persisted = HD2WeaponRegistry.persist(updated);

        send(context.getSource(), String.format(
                "§6[HD2Weapons] §f%s §7pen=%d std=%.2f dur=%.2f §7(%s)",
                updated.label(), updated.penetration(), updated.standardDamage(),
                updated.durableDamage(),
                persisted ? "delta saved to config/hd2weapons/weapons (removed if identical to default)"
                        : "RUNTIME ONLY - write failed"));
        return 1;
    }

    private static int resetOverlay(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> context, String gun) {
        boolean ok = HD2WeaponRegistry.resetOverlay(gun);
        if (!ok) {
            context.getSource().sendFailure(Component.literal(
                    "§c[HD2Weapons] failed to reset overlay for: " + gun));
            return 0;
        }
        send(context.getSource(), "§6[HD2Weapons] §f"
                + (gun.equalsIgnoreCase("all") ? "all weapon overrides" : gun)
                + " §6restored to packaged defaults (overlay json removed)");
        return 1;
    }

    private static int reload(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        int n = HD2WeaponRegistry.reloadOverlay();
        send(context.getSource(), "§6[HD2Weapons] reloaded §f" + n
                + "§6 overlay definition(s) from §f" + HD2WeaponRegistry.CONFIG_DIR);
        return n;
    }

    // ------------------------------------------------------------------ debug dump

    private static void dump(ServerPlayer player) {
        ItemStack stack = player.getMainHandItem();
        ResourceLocation gunId = gunIdOf(stack);
        IGunOperator operator = IGunOperator.fromLivingEntity(player);
        ReloadState reload = operator != null ? operator.getSynReloadState() : null;

        send(player, "§6[HD2Weapons] Debug");
        send(player, "  Gun ID          : " + na(gunId));
        send(player, "  Ammo count      : " + ammoCount(stack));
        send(player, "  Reload state    : " + (reload == null ? "N/A" : reload.getStateType().name()));
        send(player, "  Reload countdown: " + (reload == null ? "N/A" : reload.getCountDown()));
        send(player, "  Is aiming       : " + (operator == null ? "N/A" : operator.getSynIsAiming()));
        send(player, "  Aiming progress : " + (operator == null ? "N/A" : operator.getSynAimingProgress()));
        send(player, "  Sprint time     : " + (operator == null ? "N/A" : operator.getSynSprintTime()));
        send(player, "  Is bolting      : " + (operator == null ? "N/A" : operator.getSynIsBolting()));
        send(player, "  Shoot cooldown  : " + (operator == null ? "N/A" : operator.getSynShootCoolDown()));

        HD2WeaponDefinition def = gunId == null ? null : HD2WeaponRegistry.get(gunId).orElse(null);
        send(player, "  HD2 metadata    : " + (def == null ? "N/A (not registered)"
                : String.format("pen=%d std=%.2f dur=%.2f stagger=%.2f",
                def.penetration(), def.standardDamage(), def.durableDamage(), def.stagger())));
    }

    private static ResourceLocation gunIdOf(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        CustomData custom = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = custom.copyTag();
        if (!tag.contains(GunItemDataAccessor.GUN_ID_TAG)) {
            return null;
        }
        try {
            return ResourceLocation.parse(tag.getString(GunItemDataAccessor.GUN_ID_TAG));
        } catch (Exception e) {
            return null;
        }
    }

    private static String ammoCount(ItemStack stack) {
        if (stack.isEmpty() || gunIdOf(stack) == null) {
            return "N/A";
        }
        try {
            // Read the tag directly: GunItemDataAccessor is an interface whose default
            // methods cannot be called without implementing IGun in full.
            CustomData custom = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
            CompoundTag tag = custom.copyTag();
            if (!tag.contains(GunItemDataAccessor.GUN_CURRENT_AMMO_COUNT_TAG)) {
                return "N/A";
            }
            return String.valueOf(tag.getInt(GunItemDataAccessor.GUN_CURRENT_AMMO_COUNT_TAG));
        } catch (Exception e) {
            return "N/A";
        }
    }

    private static String na(Object value) {
        return value == null ? "N/A" : value.toString();
    }

    private static void send(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
        // Also mirror to the server log: chat output is invisible to anyone running
        // the tests remotely, and the point of these commands is remote verification.
        com.myhd2.hd2weapons.HD2Weapons.logger().info("[HD2Weapons][cmd] {}",
                text.replaceAll("§.", ""));
    }

    private static void send(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal(text));
        com.myhd2.hd2weapons.HD2Weapons.logger().info("[HD2Weapons][debug] {} :: {}",
                player.getName().getString(), text.replaceAll("§.", ""));
    }
}
