package com.myhd2.hd2weapons.stratagem.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.StratagemDefinition;
import com.myhd2.hd2weapons.stratagem.StratagemPhase;
import com.myhd2.hd2weapons.stratagem.StratagemPlayerState;
import com.myhd2.hd2weapons.stratagem.StratagemRegistry;
import com.myhd2.hd2weapons.stratagem.StratagemRejectReason;
import com.myhd2.hd2weapons.stratagem.StratagemRuntime;
import com.myhd2.hd2weapons.stratagem.StratagemService;
import com.myhd2.hd2weapons.stratagem.entity.SuperDestroyerEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code /hd2stratagem} —— 战备调试命令。
 * <p>
 * 要求的六个子命令全部实现（{@code list} / {@code status} / {@code give} /
 * {@code cooldown reset} / {@code call} / {@code cancel}），另外加了两个明显有用的：
 * {@code take}（验收矩阵 A.3「未装备无法调用」需要一个卸下的手段）与
 * {@code reload}（§21 的 reload 能力需要一个触发点，不然只能靠 {@code /reload}）。
 * <p>
 * <b>{@code call} 是 DEBUG OVERRIDE。</b> 它绕过输入、装备与冷却检查，并且<b>必须</b>
 * 打出一行明显的 {@code DEBUG OVERRIDE} —— 否则将来看到日志里有一条战备记录，
 * 会分不清是玩家真的叫了还是有人手打的。
 * <p>
 * 输出只在命令执行时产生，没有任何每 tick 的东西。
 */
public final class StratagemCommand {

    /** 需要 OP 等级 2。这些是调试命令，不是玩法入口。 */
    private static final int PERMISSION = 2;

    /** 找超级驱逐舰的搜索半径；必须大于巡航高度。 */
    private static final double SEARCH_RADIUS = 400.0D;

    /** 巡航高度可调范围。低于 20 会撞到树，高于 320 会超出渲染距离。 */
    private static final double MIN_ALTITUDE = 20.0D;
    private static final double MAX_ALTITUDE = 320.0D;

    /** 补齐战备 id。 */
    private static final SuggestionProvider<CommandSourceStack> ID_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(
                    StratagemRegistry.all().stream().map(def -> def.id().toString()).toList(),
                    builder);

    private StratagemCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // 短指令：清全部冷却。
        // ⚠️ 这一条上一轮**没注册成功** —— 补丁的锚点写成了 `Commands.literal(ROOT)`，
        // 而实际代码里是字面量 "hd2stratagem"，所以静默 MISS，小段实测"说没这个命令"。
        // 教训：脚本化改代码时**每一条 MISS 都要处理**，不能只看最后那句 "patched N files"。
        dispatcher.register(Commands.literal("hd2cd")
                .requires(source -> source.hasPermission(PERMISSION))
                .executes(context -> resetCooldown(context.getSource(), null)));

        dispatcher.register(Commands.literal("hd2stratagem")
                .requires(source -> source.hasPermission(PERMISSION))

                .then(Commands.literal("list").executes(context -> list(context.getSource())))

                .then(Commands.literal("status").executes(context -> status(context.getSource())))

                .then(Commands.literal("give")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(ID_SUGGESTIONS)
                                .executes(context -> give(context.getSource(),
                                        StringArgumentType.getString(context, "id"), true))))

                .then(Commands.literal("take")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(ID_SUGGESTIONS)
                                .executes(context -> give(context.getSource(),
                                        StringArgumentType.getString(context, "id"), false))))

                .then(Commands.literal("cooldown")
                        .then(Commands.literal("reset")
                                .executes(context -> resetCooldown(context.getSource(), null))
                                .then(Commands.argument("id", StringArgumentType.string())
                                        .suggests(ID_SUGGESTIONS)
                                        .executes(context -> resetCooldown(context.getSource(),
                                                StringArgumentType.getString(context, "id"))))))

                .then(Commands.literal("call")
                        .then(Commands.argument("id", StringArgumentType.string())
                                .suggests(ID_SUGGESTIONS)
                                .executes(context -> call(context.getSource(),
                                        StringArgumentType.getString(context, "id")))))

                .then(Commands.literal("cancel")
                        .executes(context -> cancel(context.getSource())))

                .then(Commands.literal("destroyer")
                        .executes(context -> destroyerSpawn(context.getSource(), null))
                        .then(Commands.literal("spawn")
                                .executes(context -> destroyerSpawn(context.getSource(), null)))
                        .then(Commands.literal("despawn")
                                .executes(context -> destroyerDespawn(context.getSource())))
                        .then(Commands.literal("altitude")
                                .then(Commands.argument("y", DoubleArgumentType.doubleArg(
                                                StratagemCommand.MIN_ALTITUDE,
                                                StratagemCommand.MAX_ALTITUDE))
                                        .executes(context -> destroyerAltitude(context.getSource(),
                                                DoubleArgumentType.getDouble(context, "y"))))))

                .then(Commands.literal("reload")
                        .executes(context -> reload(context.getSource()))));
    }

    // ------------------------------------------------------------------ 子命令

    private static int list(CommandSourceStack source) {
        List<StratagemDefinition> all = StratagemRegistry.all();
        source.sendSuccess(() -> Component.literal(
                "[HD2] Stratagems: " + all.size() + " definition(s), "
                        + StratagemRegistry.snapshot().payloads().size() + " payload(s)"), false);
        for (StratagemDefinition def : all) {
            source.sendSuccess(() -> Component.literal("  " + def.id()
                    + "  \"" + def.display() + "\""
                    + "  [" + def.category() + "]"
                    + "  code=" + def.sequenceString()
                    + "  callIn=" + def.callInTicks() + "t"
                    + "  cd=" + def.cooldownTicks() + "t"
                    + "  charges=" + (def.unlimitedCharges() ? "inf" : def.maxCharges())
                    + "  " + def.rechargeMode()
                    + "  target=" + def.targetingMode()
                    + "  payload=" + def.payloadId()
                    + (def.enabled() ? "" : "  (DISABLED)")
                    + (def.defaultEquipped() ? "  (default loadout)" : "")
                    + "  <" + def.source() + ">"), false);
        }
        for (String error : StratagemRegistry.errors()) {
            source.sendFailure(Component.literal("[HD2] registry error: " + error));
        }
        return all.size();
    }

    private static int status(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal(
                "[HD2] stratagem runtime: activeCalls=" + StratagemRuntime.activeCallCount()
                        + " activeBeacons=" + StratagemRuntime.activeBeaconCount()
                        + " created=" + StratagemRuntime.callsCreated()
                        + " completed=" + StratagemRuntime.callsCompleted()
                        + " cancelled=" + StratagemRuntime.callsCancelled()), false);

        for (var call : StratagemRuntime.activeCalls()) {
            source.sendSuccess(() -> Component.literal("  call " + call.callInstanceId()
                    + "  owner=" + call.ownerId()
                    + "  stratagem=" + call.definition().id()
                    + "  landed=" + call.landed()
                    + "  executed=" + call.executed()
                    + "  beaconId=" + call.beaconEntityId()
                    + "  level=" + call.levelKey().location()), false);
        }

        ServerPlayer player = source.getPlayer();
        if (player == null) {
            return 1;
        }
        StratagemPlayerState state = StratagemRuntime.peek(player.getUUID());
        if (state == null) {
            source.sendSuccess(() -> Component.literal(
                    "  (no runtime state for you yet - call something first)"), false);
            return 1;
        }
        // ⚠️ ONE CLOCK - see StratagemRuntime.now().
        long now = StratagemRuntime.now();
        source.sendSuccess(() -> Component.literal("  phase=" + state.phase()
                + "  entered=" + enteredString(state)
                + "  pending=" + state.pendingId()
                + "  activeCalls=" + state.activeCallCount() + " " + state.activeCallIds()
                + "  equipped=" + state.equipped()), false);
        // 逐个装备项打印"现在挡着它的东西"：COOLDOWN 模式是剩余冷却，CHARGES 模式是
        // 下一格回充还剩多久 + 剩余次数。两种模式的闸门不是同一个量，所以分列显示。
        for (ResourceLocation id : state.equipped()) {
            StratagemDefinition def = StratagemRegistry.get(id);
            if (def == null) {
                source.sendSuccess(() -> Component.literal("  " + id + ": (definition gone)"),
                        false);
                continue;
            }
            int gate = state.remainingGateTicks(def, now);
            int charges = state.chargesOf(def, now);
            source.sendSuccess(() -> Component.literal("  " + id
                    + "  gate=" + gate + "t (" + String.format("%.1f", gate / 20.0F) + "s)"
                    + "  charges=" + (charges < 0 ? "inf" : charges + "/" + def.maxCharges())
                    + "  usable=" + (state.usability(def, now) == StratagemRejectReason.NONE)),
                    false);
        }
        return 1;
    }

    private static int give(CommandSourceStack source, String rawId, boolean equip) {
        StratagemDefinition def = resolve(source, rawId);
        if (def == null) {
            return 0;
        }
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        StratagemPlayerState state = StratagemRuntime.state(player.getUUID());
        boolean changed = equip ? state.equip(def) : state.unequip(def.id());
        // 装备变了 → 面板要重画。
        StratagemService.sendLoadout(player, state, StratagemRuntime.now());
        source.sendSuccess(() -> Component.literal("[HD2] " + (equip ? "equipped " : "unequipped ")
                + def.id() + (changed ? "" : " (no change)")
                + "  loadout=" + state.equipped()), true);
        return changed ? 1 : 0;
    }

    private static int resetCooldown(CommandSourceStack source, String rawId) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        // 单次赋值，因此可以进下面的 lambda。
        final ResourceLocation only;
        if (rawId != null) {
            StratagemDefinition def = resolve(source, rawId);
            if (def == null) {
                return 0;
            }
            only = def.id();
        } else {
            only = null;
        }
        StratagemPlayerState state = StratagemRuntime.state(player.getUUID());
        final int cleared = state.resetCooldown(only);
        source.sendSuccess(() -> Component.literal("[HD2] cooldown reset: " + cleared
                + " entr" + (cleared == 1 ? "y" : "ies") + " cleared"
                + (only == null ? " (all)" : " (" + only + ")")), true);
        return cleared;
    }

    /**
     * {@code /hd2stratagem call <id>} —— <b>DEBUG OVERRIDE</b>。
     * <p>
     * 绕过输入序列、装备状态与冷却。产出的仍然是一次正常的权威呼叫（真信标、真延迟、
     * 真进冷却），所以它可以用来验证完整链路而不只是"命令能打印一行字"。
     */
    private static int call(CommandSourceStack source, String rawId) {
        StratagemDefinition def = resolve(source, rawId);
        if (def == null) {
            return 0;
        }
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        // 必须显眼。见类注释。
        source.sendSuccess(() -> Component.literal(
                "DEBUG OVERRIDE - forcing stratagem call: " + def.id()
                        + " (input sequence, loadout and cooldown checks bypassed)"), true);
        HD2Weapons.logger().warn("[HD2Weapons] DEBUG OVERRIDE - {} forced stratagem call {} "
                + "(bypassing input/loadout/cooldown)", player.getName().getString(), def.id());

        boolean ok = StratagemService.debugForceCall(player, def);
        if (!ok) {
            source.sendFailure(Component.literal(
                    "[HD2] DEBUG OVERRIDE rejected - see the status message above"));
            return 0;
        }
        return 1;
    }

    private static int cancel(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        StratagemPlayerState state = StratagemRuntime.state(player.getUUID());
        boolean had = state.activeCallCount() > 0
                || state.phase() != StratagemPhase.IDLE;
        StratagemService.handleInput(player,
                com.myhd2.hd2weapons.stratagem.network.StratagemInputPayload.cancel());
        source.sendSuccess(() -> Component.literal("[HD2] stratagem cancelled"
                + (had ? "" : " (nothing was active)")), true);
        return had ? 1 : 0;
    }

    /**
     * 召唤超级驱逐舰到呼叫者头顶。
     * <p>
     * <b>为什么要有一条命令。</b> 后续扩展要求"进任务后它应该出现在玩家上空"，
     * 但小段明确说了**不想去任务服测**。有这条命令就可以在任意世界、任意维度里
     * 直接把它摆出来，炮弹也立刻就能"从船上来"。
     *
     * @param altitude 覆盖巡航高度；null = 用默认值
     */
    private static int destroyerSpawn(CommandSourceStack source, Double altitude) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        SuperDestroyerEntity existing = SuperDestroyerEntity.findNear(level, player.position(),
                player.getUUID(), SEARCH_RADIUS);
        if (existing != null) {
            source.sendSuccess(() -> Component.literal(
                    "[HD2] a super destroyer is already above you (id " + existing.getId()
                            + ", y=" + String.format("%.1f", existing.getY())
                            + "). Use /hd2stratagem destroyer despawn to remove it."), false);
            return 0;
        }
        double y = altitude == null ? SuperDestroyerEntity.DEFAULT_ALTITUDE : altitude;
        SuperDestroyerEntity ship = SuperDestroyerEntity.summonFor(level, player, y);
        source.sendSuccess(() -> Component.literal("[HD2] super destroyer summoned at y="
                + String.format("%.1f", ship.getY())
                + " (id " + ship.getId() + ")"), true);
        return 1;
    }

    private static int destroyerDespawn(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        SuperDestroyerEntity ship = SuperDestroyerEntity.findNear(level, player.position(),
                player.getUUID(), SEARCH_RADIUS);
        if (ship == null) {
            source.sendFailure(Component.literal("[HD2] no super destroyer above you"));
            return 0;
        }
        int id = ship.getId();
        ship.discard();
        source.sendSuccess(() -> Component.literal("[HD2] super destroyer " + id + " removed"),
                true);
        return 1;
    }

    private static int destroyerAltitude(CommandSourceStack source, double altitude) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[HD2] player only"));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        SuperDestroyerEntity ship = SuperDestroyerEntity.findNear(level, player.position(),
                player.getUUID(), SEARCH_RADIUS);
        if (ship == null) {
            source.sendFailure(Component.literal("[HD2] no super destroyer above you"));
            return 0;
        }
        ship.setAltitude(altitude);
        source.sendSuccess(() -> Component.literal("[HD2] super destroyer altitude -> "
                + String.format("%.0f", altitude)), true);
        return 1;
    }

    private static int reload(CommandSourceStack source) {
        boolean ok = StratagemRegistry.reload(source.getServer().getResourceManager());
        if (ok) {
            int n = StratagemRegistry.all().size();
            source.sendSuccess(() -> Component.literal(
                    "[HD2] stratagem registry reloaded: " + n + " definition(s)"), true);
            return n;
        }
        source.sendFailure(Component.literal(
                "[HD2] stratagem reload REJECTED - previous snapshot kept. Errors:"));
        for (String error : StratagemRegistry.errors()) {
            source.sendFailure(Component.literal("  " + error));
        }
        return 0;
    }

    // ------------------------------------------------------------------ 工具

    /** 把玩家输入解析成一个已加载的战备。找不到就报错并返回 null。 */
    private static StratagemDefinition resolve(CommandSourceStack source, String rawId) {
        ResourceLocation id = parseId(rawId);
        StratagemDefinition def = id == null ? null : StratagemRegistry.get(id);
        if (def == null) {
            source.sendFailure(Component.literal("[HD2] unknown stratagem '" + rawId + "'"
                    + " (try /hd2stratagem list)"));
            return null;
        }
        return def;
    }

    /**
     * 接受 {@code orbital_precision_strike} 与 {@code hd2weapons:orbital_precision_strike} 两种写法。
     * 少打一个命名空间就报"找不到"是很烦人的，而这里的 id 空间本来就只有我们自己。
     */
    private static ResourceLocation parseId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.contains(":")) {
            trimmed = HD2Weapons.MOD_ID + ":" + trimmed;
        }
        return ResourceLocation.tryParse(trimmed);
    }

    private static String enteredString(StratagemPlayerState state) {
        List<String> out = new ArrayList<>();
        for (var dir : state.entered()) {
            out.add(String.valueOf(dir.code()));
        }
        return String.join("", out);
    }
}
