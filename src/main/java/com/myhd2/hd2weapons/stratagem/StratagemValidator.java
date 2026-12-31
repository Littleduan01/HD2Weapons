package com.myhd2.hd2weapons.stratagem;

import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 战备数据集的加载期校验器。
 * <p>
 * <b>为什么从 {@code StratagemRegistry} 里搬出来。</b> 原来的实现是 Registry 的一个私有方法，
 * 而 Registry 引用了 Gson / FMLPaths / ResourceManager —— 于是这个校验器<b>只能起一个服务器
 * 才能跑到</b>，也就等于永远不会被测。它恰好是战备数据的第一道防线（重复序列、
 * 互为前缀、payload 缺失都在这里拦），因此必须能离线跑。
 * <p>
 * 搬出来之后这个类只依赖 {@link ResourceLocation} 与两个 record，可以用纯 JDK 编译，
 * 由 {@code tools/sim_stratagem.py} 驱动自测。
 * <p>
 * <b>失败语义是"整次 reload 放弃"而不是"跳过这一条"</b>校验全部 → 失败保留旧快照）。
 * 调用方拿到非空 errors 就丢掉新快照。
 */
public final class StratagemValidator {

    private StratagemValidator() {
    }

    /**
     * 全量校验。
     * <p>
     * 每条错误都带上是哪个 id 的哪个字段 —— 否则一次 reload 失败后只能靠逐文件重读去找问题。
     *
     * @param errors 追加式错误列表；非空即表示整次加载应当被拒绝
     */
    public static void validate(Map<ResourceLocation, StratagemDefinition> definitions,
                                Map<ResourceLocation, StratagemPayloadDefinition> payloads,
                                List<String> errors) {
        if (definitions.isEmpty()) {
            errors.add("定义表为空（随包 data/hd2weapons/stratagems/ 里没有任何战备）");
        }

        for (StratagemPayloadDefinition payload : payloads.values()) {
            String where = "payload " + payload.id();
            if (payload.kind() == null) {
                errors.add(where + ": kind 不是合法值");
            }
            if (payload.directDamage() < 0.0F || payload.explosionDamage() < 0.0F) {
                errors.add(where + ": 伤害不能为负");
            }
            if (payload.explosionRadius() < 0.0F
                    || payload.explosionRadius() > StratagemPayloadDefinition.MAX_EXPLOSION_RADIUS) {
                errors.add(where + ": explosionRadius 越界 0.."
                        + StratagemPayloadDefinition.MAX_EXPLOSION_RADIUS);
            }
            // ⚠️ 这里比的是**原始字段**，不是 effectiveInnerRadius()。
            //
            // 离线自测抓到过一个版本：那一版写的是
            //     if (payload.effectiveInnerRadius() > payload.explosionRadius()) ...
            // 而 effectiveInnerRadius() 内部会 min(inner, radius) 钳制一遍 ——
            // 于是"内半径 12、外半径 4"这种明显写反的数据会被钳成 4，
            // 判据恒为 false，永远检不出来。校验器读被钳制过的值，等于没有校验。
            if (payload.explosionInnerRadius() > 0.0F
                    && payload.explosionInnerRadius() > payload.explosionRadius() + 1.0E-4F) {
                errors.add(where + ": 内半径 " + payload.explosionInnerRadius()
                        + " 大于外半径 " + payload.explosionRadius());
            }
            if (payload.explosionPenetration() < 0 || payload.explosionPenetration() > 10) {
                errors.add(where + ": explosionPenetration 越界 0..10（HD2 十级护甲体系）");
            }
            if (payload.directPenetration() < 0 || payload.directPenetration() > 10) {
                errors.add(where + ": directPenetration 越界 0..10（HD2 十级护甲体系）");
            }
            if (payload.delayTicks() < 0
                    || payload.delayTicks() > StratagemPayloadDefinition.MAX_DELAY_TICKS) {
                errors.add(where + ": delayTicks 越界 0.."
                        + StratagemPayloadDefinition.MAX_DELAY_TICKS);
            }
            if (payload.hasDirect()
                    && (payload.effectiveDirectRadius() < StratagemPayloadDefinition.MIN_DIRECT_RADIUS
                    || payload.effectiveDirectRadius()
                            > StratagemPayloadDefinition.MAX_DIRECT_RADIUS)) {
                errors.add(where + ": directRadius 越界 "
                        + StratagemPayloadDefinition.MIN_DIRECT_RADIUS + ".."
                        + StratagemPayloadDefinition.MAX_DIRECT_RADIUS);
            }
            // ⚠️ **下面这两条（以及 barrage 系列）正常情况下不可达。**
            //
            // 它们检查的字段在 `StratagemRegistry.parsePayload` 里已经被 clamp 过 ——
            // 校验器看到的是夹过的值，所以判据恒为 false。
            //
            // 保留它们是为了"将来有人去掉 clamp"时还有一道；但**真正的护栏是
            // registry 里的 clampInt / clampFloat**（夹了就记 warn）。
            // 不要以为写了这几行就等于守住了 —— 那是这一版差点犯的错。
            if (payload.terrainRadius() < 0.0F
                    || payload.terrainRadius() > StratagemPayloadDefinition.MAX_TERRAIN_RADIUS) {
                errors.add(where + ": terrainRadius " + payload.terrainRadius()
                        + " 越界 0.." + StratagemPayloadDefinition.MAX_TERRAIN_RADIUS);
            }
            if (payload.igniteSeconds() < 0.0F
                    || payload.igniteSeconds() > StratagemPayloadDefinition.MAX_IGNITE_SECONDS) {
                errors.add(where + ": igniteSeconds " + payload.igniteSeconds()
                        + " 越界 0.." + StratagemPayloadDefinition.MAX_IGNITE_SECONDS);
            }
            if (payload.fireDamage() < 0.0F
                    || payload.fireDamage() > StratagemPayloadDefinition.MAX_FIRE_DAMAGE) {
                errors.add(where + ": fireDamage " + payload.fireDamage()
                        + " 越界 0.." + StratagemPayloadDefinition.MAX_FIRE_DAMAGE);
            }
            if (payload.firePenetration() < 0 || payload.firePenetration() > 10) {
                errors.add(where + ": firePenetration 越界 0..10（HD2 十级护甲体系）");
            }
            if (payload.groundFireSeconds() < 0.0F
                    || payload.groundFireSeconds()
                            > StratagemPayloadDefinition.MAX_IGNITE_SECONDS) {
                errors.add(where + ": groundFireSeconds " + payload.groundFireSeconds()
                        + " 越界 0.." + StratagemPayloadDefinition.MAX_IGNITE_SECONDS);
            }
            if (payload.fireDamage() > 0.0F && !payload.isIncendiary()) {
                errors.add(where + ": 配了 fireDamage 但 igniteSeconds=0 —— "
                        + "火不会烧起来，这个伤害永远结算不到");
            }
            // ⚠️ **UTILITY 是反过来的一条判据**（2026-10-03 加）。
            //
            // 这一条不是"放宽"，是"换一个方向守"：普通载荷不能什么都不做，
            // 而 UTILITY 载荷**必须**什么都不做。理由是它唯一的正当用途是
            // targetingMode=SELF 的"上传数据"那一类 —— 效果整个由订阅
            // `StratagemSelfCallEvent` 的模块提供。而 SELF 是在**呼叫者脚下**结算的，
            // 所以"UTILITY 里其实配了伤害"不是一条无害的冗余数据，而是**在写数据的人
            // 自己脚下炸的一发**。这两条一起，才让"空载荷"既不是错误、也不是后门。
            if (payload.kind() == StratagemPayloadDefinition.Kind.UTILITY) {
                String what = "";
                if (payload.hasDirect()) {
                    what += " 直接伤害 " + payload.directDamage();
                }
                if (payload.hasExplosion()) {
                    what += " 爆炸 " + payload.explosionDamage() + "@" + payload.explosionRadius();
                }
                if (payload.breaksTerrain()) {
                    what += " 地形破坏 r=" + payload.terrainRadius();
                }
                if (payload.isIncendiary()) {
                    what += " 燃烧 " + payload.igniteSeconds() + "s";
                }
                if (!what.isEmpty()) {
                    errors.add(where + ": kind=UTILITY 必须是**完全无效果**的载荷，却配了"
                            + what + " —— SELF 在呼叫者脚下结算，这会炸到呼叫的人自己");
                }
            } else if (!payload.hasDirect() && !payload.hasExplosion()) {
                errors.add(where + ": 直接段与爆炸段都为空，这个载荷不会造成任何效果"
                        + "（确实要有意为之，就把 kind 写成 UTILITY，并配给 targetingMode=SELF）");
            }
        }

        Map<String, ResourceLocation> sequences = new HashMap<>();
        List<StratagemDefinition> enabled = new ArrayList<>();
        for (StratagemDefinition def : definitions.values()) {
            String where = "stratagem " + def.id();
            if (def.category() == null) {
                errors.add(where + ": category 不是合法值");
            }
            if (def.rechargeMode() == null) {
                errors.add(where + ": rechargeMode 不是合法值");
            }
            if (def.targetingMode() == null) {
                errors.add(where + ": targetingMode 不是合法值");
            }
            if (def.sequenceLength() == 0) {
                errors.add(where + ": inputSequence 为空");
            }
            if (def.sequenceLength() > StratagemDefinition.MAX_SEQUENCE_LENGTH) {
                errors.add(where + ": inputSequence 超过 "
                        + StratagemDefinition.MAX_SEQUENCE_LENGTH + " 步");
            }
            if (def.callInTicks() < 0 || def.callInTicks() > StratagemDefinition.MAX_CALL_IN_TICKS) {
                errors.add(where + ": callInTimeTicks 越界 0.."
                        + StratagemDefinition.MAX_CALL_IN_TICKS);
            }
            if (def.cooldownTicks() < 0
                    || def.cooldownTicks() > StratagemDefinition.MAX_COOLDOWN_TICKS) {
                errors.add(where + ": cooldownTicks 越界 0.."
                        + StratagemDefinition.MAX_COOLDOWN_TICKS);
            }
            if (def.maxCharges() != -1
                    && (def.maxCharges() < 1 || def.maxCharges() > StratagemDefinition.MAX_CHARGES)) {
                errors.add(where + ": maxCharges 必须是 -1 或 1.."
                        + StratagemDefinition.MAX_CHARGES);
            }
            if (def.rechargeMode() == StratagemDefinition.RechargeMode.CHARGES
                    && def.unlimitedCharges()) {
                errors.add(where + ": rechargeMode=CHARGES 却写了 maxCharges=-1");
            }
            // ⚠️ **反方向也要拦**：COOLDOWN 模式下 maxCharges 是**完全惰性**的 ——
            // `applyCallCost` 的 COOLDOWN 分支不扣次数，`usability` 也不看次数，
            // 于是面板会永远显示"3/3"，而那 3 格一次都不会掉。写这个组合的人
            // 十有八九想要的是 CHARGES。
            //
            // 更要紧的是**客户端靠这一条判读模式**：{@code StratagemLoadoutPayload.Entry}
            // 只带 maxCharges，不带 rechargeMode（见 {@link StratagemReadiness#gateOpen}）。
            // 两种模式的服务端闸门不是同一条式子（COOLDOWN 看冷却 / CHARGES 看次数），
            // 所以"maxCharges 是不是 -1"必须**恰好等价于**"是不是 COOLDOWN 模式"。
            // 这条不变式原来只拦了一半（上面那条），这里补上另一半。
            if (def.rechargeMode() == StratagemDefinition.RechargeMode.COOLDOWN
                    && !def.unlimitedCharges()) {
                errors.add(where + ": rechargeMode=COOLDOWN 却写了 maxCharges="
                        + def.maxCharges() + "（COOLDOWN 模式下次数不会被扣，"
                        + "要次数请用 rechargeMode=CHARGES）");
            }
            if (def.payloadId() == null) {
                errors.add(where + ": payloadId 缺失或不可解析");
            } else if (!payloads.containsKey(def.payloadId())) {
                errors.add(where + ": payloadId " + def.payloadId() + " 找不到对应的载荷定义");
            } else {
                // UTILITY 载荷的**全部意义**是"效果由 SELF 那条事件路径认领"。
                // 投出信标去送一个 UTILITY 载荷，得到的是一颗有音效、有闪光、不炸任何东西的
                // 炮弹 —— 玩家会读成"战备坏了"。所以这个组合在加载期就拦掉，而不是等实机。
                StratagemPayloadDefinition payload = payloads.get(def.payloadId());
                if (payload.kind() == StratagemPayloadDefinition.Kind.UTILITY
                        && def.targetingMode() != StratagemDefinition.TargetingMode.SELF
                        && def.targetingMode() != StratagemDefinition.TargetingMode.THROWN_BEACON) {
                    errors.add(where + ": payload " + def.payloadId()
                            + " 的 kind=UTILITY 目前只支持 SELF 或 THROWN_BEACON，targetingMode="
                            + def.targetingMode());
                }
            }
            if (!def.enabled()) {
                continue;
            }
            enabled.add(def);
        }

        // 输入序列在**启用**的战备之间必须唯一，且不能互为前缀。
        //
        // 这两个约束不是洁癖：输入会话是靠"逐字符过滤候选集"推进的，
        // 如果 A 的码是 B 的前缀，输入 A 的三步后会同时匹配 A（已完成）和 B（未完成），
        // 如果两个码完全相同，走完整个码会匹配到两个战备。两种情况下服务端都只能拒绝，
        // 玩家看到的是"这个码用不了"，而不是数据错了 —— 所以在加载期就拦住。
        for (StratagemDefinition def : enabled) {
            String seq = def.sequenceString();
            ResourceLocation clash = sequences.put(seq, def.id());
            if (clash != null) {
                errors.add("stratagem " + def.id() + ": 输入序列 " + seq + " 与 " + clash + " 重复");
            }
        }
        for (StratagemDefinition a : enabled) {
            for (StratagemDefinition b : enabled) {
                if (a == b) {
                    continue;
                }
                String sa = a.sequenceString();
                String sb = b.sequenceString();
                if (sa.length() < sb.length() && sb.startsWith(sa)) {
                    errors.add("stratagem " + a.id() + ": 序列 " + sa + " 是 " + b.id()
                            + " 的 " + sb + " 的前缀，输入会提前匹配");
                }
            }
        }
    }
}
