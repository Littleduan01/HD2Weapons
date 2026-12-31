package com.myhd2.hd2weapons.stratagem;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.AddReloadListenerEvent;

import java.io.Reader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 战备定义与载荷定义的加载器。
 * <p>
 * <b>照抄既有模式，不发明新机制。</b> 结构与
 * {@code com.myhd2.hd2weapons.data.HD2WeaponRegistry} 和
 * {@code com.myhd2.hd2enemies.data.TerminidDefinitionRegistry} 同构：两份来源、覆盖层优先、
 * 加载期全量校验、构建不可变快照、原子替换。
 * <p>
 * 两份来源：
 * <ol>
 *   <li>{@code data/hd2weapons/stratagems/*.json} + {@code data/hd2weapons/stratagem_payloads/*.json}
 *       —— jar 内随包的默认值；</li>
 *   <li>{@code config/hd2weapons/stratagems/*.json} + {@code config/hd2weapons/stratagem_payloads/*.json}
 *       —— 服务器机器上的覆盖层，<b>整份替换</b>同 id 的定义（不做字段级合并，
 *       否则"为什么这个值不是文件里写的"就没法回答了）。</li>
 * </ol>
 * <p>
 * <b>失败策全量校验，任何一条不合格 → 整次 reload 放弃，保留旧快照。</b>
 * 这与 Terminid 那边"只警告不拒绝"不同，是刻意的：战备的输入序列是<b>互相约束</b>的
 * （不能重复、不能互为前缀），半加载的数据集会让某个码匹配到两个战备或匹配不到，
 * 那比"整个战备系统暂时停摆"更难查。校验错误会全部打进日志与
 * {@code /hd2stratagem reload} 的输出。
 * <p>
 * <b>只读一次。</b> 启动 / 资源 reload / 显式 {@code /hd2stratagem reload} 时加载，
 * <b>绝不在命中路径或每 tick 读文件</b>。
 */
public final class StratagemRegistry {

    /** jar 内定义目录名（{@code data/hd2weapons/<这个名字>/}）。 */
    private static final String DEFINITION_DIR = "stratagems";
    /** jar 内载荷目录名。 */
    private static final String PAYLOAD_DIR = "stratagem_payloads";

    private static final Gson GSON = new Gson();

    /** 可写覆盖层目录。 */
    public static final Path CONFIG_DIR =
            FMLPaths.CONFIGDIR.get().resolve("hd2weapons").resolve(DEFINITION_DIR);
    /** 载荷覆盖层目录。 */
    public static final Path PAYLOAD_CONFIG_DIR =
            FMLPaths.CONFIGDIR.get().resolve("hd2weapons").resolve(PAYLOAD_DIR);

    /** 一次加载的完整结果。不可变。 */
    public record Snapshot(Map<ResourceLocation, StratagemDefinition> definitions,
                           Map<ResourceLocation, StratagemPayloadDefinition> payloads,
                           List<StratagemDefinition> ordered,
                           int packagedDefinitions,
                           int overlayDefinitions,
                           List<String> errors) {

        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of(), List.of(), 0, 0, List.of());

        /** 默认 loadout（§22）。 */
        public List<StratagemDefinition> defaultLoadout() {
            List<StratagemDefinition> out = new ArrayList<>();
            for (StratagemDefinition def : ordered) {
                if (def.enabled() && def.defaultEquipped()) {
                    out.add(def);
                }
            }
            return out;
        }
    }

    private static volatile Snapshot snapshot = Snapshot.EMPTY;

    private StratagemRegistry() {
    }

    /**
     * 共享的 reload listener。
     * <p>
     * 只注册服务端那一条（{@code AddReloadListenerEvent}）。<b>客户端不需要定义表</b>：
     * 输入会话的目标序列由服务端在 {@code StratagemStatePayload} 里下发，
     * 客户端因此不必自己加载 JSON，也就不存在"客户端与服务端定义不一致"这条故障线。
     */
    public static final ResourceManagerReloadListener RELOAD_LISTENER =
            StratagemRegistry::apply;

    public static void onAddReloadListener(AddReloadListenerEvent event) {
        event.addListener(RELOAD_LISTENER);
    }

    private static void apply(ResourceManager manager) {
        reload(manager);
    }

    // ------------------------------------------------------------------ 加载

    /**
     * 重新加载。校验失败时保留旧快照。
     *
     * @return 成功与否；失败原因在 {@link #errors()} 里
     */
    public static boolean reload(ResourceManager manager) {
        List<String> errors = new ArrayList<>();

        Map<ResourceLocation, StratagemPayloadDefinition> payloads = new LinkedHashMap<>();
        int packagedPayloads = loadPackaged(manager, PAYLOAD_DIR, errors,
                (id, json) -> parsePayload(json, id, "packaged"), payloads);
        loadOverlay(PAYLOAD_CONFIG_DIR, errors,
                (id, json) -> parsePayload(json, id, "overlay"), payloads);

        Map<ResourceLocation, StratagemDefinition> definitions = new LinkedHashMap<>();
        int packagedDefinitions = loadPackaged(manager, DEFINITION_DIR, errors,
                (id, json) -> parseDefinition(json, id, "packaged"), definitions);
        int overlayDefinitions = loadOverlay(CONFIG_DIR, errors,
                (id, json) -> parseDefinition(json, id, "overlay"), definitions);

        validate(definitions, payloads, errors);

        if (!errors.isEmpty()) {
            HD2Weapons.logger().error(
                    "[HD2Weapons] stratagem reload REJECTED - {} problem(s), keeping the previous "
                            + "snapshot ({} definition(s))", errors.size(), snapshot.definitions().size());
            for (String e : errors) {
                HD2Weapons.logger().error("[HD2Weapons]   stratagem: {}", e);
            }
            return false;
        }

        List<StratagemDefinition> ordered = new ArrayList<>(definitions.values());
        ordered.sort((a, b) -> a.id().toString().compareTo(b.id().toString()));

        // 原子替换：一次性换掉整个快照。已经 active 的 call 持有的是创建时的对象，
        // 因此不会出现"半新半旧"。
        snapshot = new Snapshot(Map.copyOf(definitions), Map.copyOf(payloads), List.copyOf(ordered),
                packagedDefinitions, overlayDefinitions, List.of());

        HD2Weapons.logger().info(
                "[HD2Weapons] stratagem registry: {} definition(s) ({} packaged, {} overlay), "
                        + "{} payload(s) ({} packaged)",
                definitions.size(), packagedDefinitions, overlayDefinitions,
                payloads.size(), packagedPayloads);
        for (StratagemDefinition def : ordered) {
            HD2Weapons.logger().info("[HD2Weapons]   stratagem {} -> {}", def, def.payloadId());
        }
        return true;
    }

    /** 解析器：把一个 JSON 变成对象，返回 null 表示"这个文件不是这种东西"。 */
    private interface Parser<T> {
        T parse(ResourceLocation fileId, JsonObject json);
    }

    private static <T> int loadPackaged(ResourceManager manager, String dir, List<String> errors,
                                        Parser<T> parser, Map<ResourceLocation, T> into) {
        Map<ResourceLocation, Resource> found = manager.listResources(dir,
                id -> id.getPath().endsWith(".json"));
        int count = 0;
        for (Map.Entry<ResourceLocation, Resource> entry : found.entrySet()) {
            try (Reader reader = new InputStreamReader(entry.getValue().open(),
                    StandardCharsets.UTF_8)) {
                T parsed = parser.parse(entry.getKey(), GSON.fromJson(reader, JsonObject.class));
                if (parsed != null) {
                    put(into, parsed, entry.getKey().toString(), errors);
                    count++;
                }
            } catch (Exception e) {
                errors.add(entry.getKey() + ": 读取失败 - " + e);
            }
        }
        return count;
    }

    private static <T> int loadOverlay(Path dir, List<String> errors, Parser<T> parser,
                                       Map<ResourceLocation, T> into) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        int count = 0;
        try (Stream<Path> paths = Files.list(dir)) {
            List<Path> sorted = paths
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
            for (Path path : sorted) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    T parsed = parser.parse(ResourceLocation.fromNamespaceAndPath(
                            HD2Weapons.MOD_ID, path.getFileName().toString()), 
                            GSON.fromJson(reader, JsonObject.class));
                    if (parsed != null) {
                        put(into, parsed, path.toString(), errors);
                        count++;
                    }
                } catch (Exception e) {
                    errors.add(path + ": 读取失败 - " + e);
                }
            }
        } catch (Exception e) {
            errors.add(dir + ": 无法列出目录 - " + e);
        }
        return count;
    }

    /**
     * 放进目标表，并做重复 id 检测。
     * <p>
     * 覆盖层整份替换同 id 的随包定义是<b>预期行为</b>，不算错误；只有两份<b>随包</b>文件撞 id
     * 才是数据错误。用 {@code source} 字段区分 —— 它本来就是为了日志和命令输出而存的。
     */
    private static <T> void put(Map<ResourceLocation, T> into, T value, String fileId,
                                List<String> errors) {
        ResourceLocation id = null;
        if (value instanceof StratagemDefinition def) {
            id = def.id();
        } else if (value instanceof StratagemPayloadDefinition payload) {
            id = payload.id();
        }
        if (id == null) {
            return;
        }
        T previous = into.put(id, value);
        if (previous == null) {
            return;
        }
        String prevSource = sourceOf(previous);
        String newSource = sourceOf(value);
        if ("packaged".equals(prevSource) && "packaged".equals(newSource)) {
            errors.add(fileId + ": id " + id + " 与另一份随包定义重复");
        } else {
            HD2Weapons.logger().info("[HD2Weapons] stratagem {}: {} 覆盖 {} ({})",
                    id, newSource, prevSource, fileId);
        }
    }

    private static String sourceOf(Object value) {
        if (value instanceof StratagemDefinition def) {
            return def.source();
        }
        if (value instanceof StratagemPayloadDefinition payload) {
            return payload.source();
        }
        return "unknown";
    }

    // ------------------------------------------------------------------ 解析

    private static StratagemPayloadDefinition parsePayload(JsonObject json, ResourceLocation fileId,
                                                           String source) {
        if (json == null || !json.has("id")) {
            return null;
        }
        ResourceLocation id = ResourceLocation.tryParse(json.get("id").getAsString());
        if (id == null) {
            return null;
        }
        // 爆炸穿甲先读出来，作为直接段穿甲的默认值 —— 大多数载荷两段穿甲相同，
        // 写一遍就够；不同的时候（例如 HD2 的轨道打击：弹体 AP8 / 爆炸 AP6）再单独写。
        int explosionPenetration = i(json, "explosionPenetration", 0);
        return new StratagemPayloadDefinition(
                id,
                StratagemPayloadDefinition.Kind.parse(str(json, "kind")),
                f(json, "directDamage", 0.0F),
                f(json, "directRadius", 0.0F),
                i(json, "directPenetration", explosionPenetration),
                f(json, "explosionDamage", 0.0F),
                f(json, "explosionRadius", 0.0F),
                f(json, "explosionInnerRadius", 0.0F),
                explosionPenetration,
                i(json, "delayTicks", 0),
                // 弹幕参数。缺省 = 单发，所以已有的载荷定义不用改。
                // 全部走 clamp*：**夹了就会记一条 warn**，不再静默（见 clampInt 的注释）。
                clampInt(json, "shellCount", 1, 1, StratagemPayloadDefinition.MAX_SHELL_COUNT),
                clampFloat(json, "barrageSpread", 0.0F, 0.0F,
                        StratagemPayloadDefinition.MAX_BARRAGE_SPREAD),
                clampInt(json, "barrageIntervalTicks", 0, 0,
                        StratagemPayloadDefinition.MAX_BARRAGE_INTERVAL),
                clampInt(json, "barrageWaves", 1, 1,
                        StratagemPayloadDefinition.MAX_BARRAGE_WAVES),
                clampInt(json, "barrageWaveIntervalTicks", 0, 0,
                        StratagemPayloadDefinition.MAX_WAVE_INTERVAL),
                // 落点附加效果。缺省都是 0 = 关闭，所以已有载荷定义一个字都不用改。
                clampFloat(json, "terrainRadius", 0.0F, 0.0F,
                        StratagemPayloadDefinition.MAX_TERRAIN_RADIUS),
                clampFloat(json, "igniteSeconds", 0.0F, 0.0F,
                        StratagemPayloadDefinition.MAX_IGNITE_SECONDS),
                // 地火时长。缺省 0 = 沿用 igniteSeconds（已有数据不用改）。
                clampFloat(json, "groundFireSeconds", 0.0F, 0.0F,
                        StratagemPayloadDefinition.MAX_IGNITE_SECONDS),
                // 火伤害与火穿甲。缺省 0 = 只有表现没有伤害，所以已有载荷不用改。
                clampFloat(json, "fireDamage", 0.0F, 0.0F,
                        StratagemPayloadDefinition.MAX_FIRE_DAMAGE),
                clampInt(json, "firePenetration", 0, 0, 10),
                clampInt(json, "demolitionForce",
                        StratagemPayloadDefinition.DEFAULT_DEMOLITION_FORCE,
                        0, StratagemPayloadDefinition.MAX_DEMOLITION_FORCE),
                json.has("fullRadiusDemolition") && json.get("fullRadiusDemolition").getAsBoolean(),
                json.has("creditGunId")
                        ? ResourceLocation.tryParse(json.get("creditGunId").getAsString()) : null,
                source);
    }

    private static StratagemDefinition parseDefinition(JsonObject json, ResourceLocation fileId,
                                                       String source) {
        if (json == null || !json.has("id")) {
            return null;
        }
        ResourceLocation id = ResourceLocation.tryParse(json.get("id").getAsString());
        if (id == null) {
            return null;
        }

        List<StratagemDirection> sequence = new ArrayList<>();
        if (json.has("inputSequence") && json.get("inputSequence").isJsonArray()) {
            JsonArray array = json.getAsJsonArray("inputSequence");
            for (JsonElement element : array) {
                if (!element.isJsonPrimitive()) {
                    continue;
                }
                String raw = element.getAsString().trim();
                if (raw.isEmpty()) {
                    continue;
                }
                StratagemDirection dir = StratagemDirection.byCode(raw.charAt(0));
                if (dir != null) {
                    sequence.add(dir);
                }
            }
        }

        ResourceLocation payloadId = json.has("payloadId")
                ? ResourceLocation.tryParse(json.get("payloadId").getAsString()) : null;

        return new StratagemDefinition(
                id,
                str(json, "displayName"),
                StratagemDefinition.Category.parse(str(json, "category")),
                sequence,
                i(json, "callInTimeTicks", 40),
                i(json, "cooldownTicks", 1800),
                i(json, "maxCharges", -1),
                StratagemDefinition.RechargeMode.parse(str(json, "rechargeMode")),
                StratagemDefinition.TargetingMode.parse(str(json, "targetingMode")),
                payloadId,
                !json.has("enabled") || json.get("enabled").getAsBoolean(),
                json.has("defaultEquipped") && json.get("defaultEquipped").getAsBoolean(),
                source);
    }

    private static String str(JsonObject json, String key) {
        return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : null;
    }

    private static int i(JsonObject json, String key, int fallback) {
        try {
            return json.has(key) ? json.get(key).getAsInt() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static float f(JsonObject json, String key, float fallback) {
        try {
            return json.has(key) ? json.get(key).getAsFloat() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /**
     * 夹取一个整数，**真的夹了的时候记一条警告**。
     * <p>
     * ⚠️ <b>静默夹取是最糟的一种""。</b> 后果有两层：
     * <ol>
     *   <li>数据作者把值写大了，被悄悄夹到上限，**没有任何提示** ——
     *       他只会觉得"为什么效果不对"，然后开始怀疑游戏逻辑；</li>
     *   <li>更隐蔽：它让 {@code StratagemValidator} 里对应的范围检查
     *       <b>永远不触发</b>（校验器看到的是夹过的值）。一个永远不响的检查器
     *       比没有检查器更误导人 —— 它会让人以为"这一项已经被守住了"。</li>
     * </ol>
     * 所以夹了就要说出来。
     * <p>
     * <b>缺省值不算夹取。</b> JSON 里没有这个键 = "这个载荷没配这一项"，是正常情况，
     * 不记警告 —— 否则每读一份没配弹幕的载荷都会刷一行日志。
     */
    private static int clampInt(JsonObject json, String key, int fallback, int lo, int hi) {
        if (!json.has(key)) {
            return fallback;
        }
        int raw = i(json, key, fallback);
        int clamped = Math.max(lo, Math.min(hi, raw));
        if (clamped != raw) {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] payload field '{}' = {} is outside {}..{} - clamped to {}. "
                            + "**The value in your data file is NOT what is being used.**",
                    key, raw, lo, hi, clamped);
        }
        return clamped;
    }

    /** 同 {@link #clampInt}，浮点版。 */
    private static float clampFloat(JsonObject json, String key, float fallback,
                                    float lo, float hi) {
        if (!json.has(key)) {
            return fallback;
        }
        float raw = f(json, key, fallback);
        float clamped = Math.max(lo, Math.min(hi, raw));
        if (clamped != raw) {
            HD2Weapons.logger().warn(
                    "[HD2Weapons] payload field '{}' = {} is outside {}..{} - clamped to {}. "
                            + "**The value in your data file is NOT what is being used.**",
                    key, raw, lo, hi, clamped);
        }
        return clamped;
    }

    // ------------------------------------------------------------------ 校验
    /**
     * 全量校验。
     * <p>
     * 实现搬到了 {@link StratagemValidator}。搬家的唯一理由是<b>可测</b>：那里不引用
     * Gson / FMLPaths / ResourceManager，因此可以用纯 JDK 编译并跑离线自测
     * （{@code tools/sim_stratagem.py}）。一个"只有起服务器才能验证"的校验器，
     * 实际上就是一个不会被验证的校验器 —— 而它恰好是战备数据的第一道防线。
     */
    private static void validate(Map<ResourceLocation, StratagemDefinition> definitions,
                                 Map<ResourceLocation, StratagemPayloadDefinition> payloads,
                                 List<String> errors) {
        StratagemValidator.validate(definitions, payloads, errors);
    }


    // ------------------------------------------------------------------ 查询

    /** 当前快照。永远非 null。 */
    public static Snapshot snapshot() {
        return snapshot;
    }

    /** 按 id 取定义，没有就 null。 */
    public static StratagemDefinition get(ResourceLocation id) {
        return id == null ? null : snapshot.definitions().get(id);
    }

    /** 按 id 取载荷，没有就 null。 */
    public static StratagemPayloadDefinition payload(ResourceLocation id) {
        return id == null ? null : snapshot.payloads().get(id);
    }

    /** 全部定义，按 id 排序。 */
    public static List<StratagemDefinition> all() {
        return snapshot.ordered();
    }

    /** 上一次加载的错误（当前快照成功时为空）。 */
    public static List<String> errors() {
        return snapshot.errors();
    }
}
