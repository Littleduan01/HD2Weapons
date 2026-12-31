package net.minecraft.resources;

import java.util.Objects;

/**
 * 离线自测用的 {@code ResourceLocation} 替身。
 * <p>
 * <b>这不是生产代码，不会进 jar。</b> 它只存在于 {@code tools/sim-stratagem-stubs/}，
 * 由 {@code tools/sim_stratagem.py} 在编译自测时临时加进源码路径。
 * <p>
 * 存在的理由：{@code StratagemValidator} / {@code StratagemPlayerState} / {@code StratagemCall}
 * 这些类本身是纯逻辑，唯一的外部依赖就是 {@code ResourceLocation}。为了能在没有 Minecraft 的
 * 情况下编译它们，需要一份最小实现 —— 只需要覆盖被测代码真正用到的那几个方法。
 * <p>
 * ⚠️ 语义必须与真品一致的地方（自测的结论才成立）：{@code tryParse} 对非法输入的
 * 容忍度（返回 null 而不是抛异常）、以及 namespace/path 的拆分规则。
 */
public final class ResourceLocation implements Comparable<ResourceLocation> {

    private final String namespace;
    private final String path;

    private ResourceLocation(String namespace, String path) {
        this.namespace = namespace;
        this.path = path;
    }

    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }

    public static ResourceLocation parse(String value) {
        ResourceLocation parsed = tryParse(value);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid location: " + value);
        }
        return parsed;
    }

    public static ResourceLocation tryParse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        int colon = trimmed.indexOf(':');
        if (colon < 0) {
            return new ResourceLocation("minecraft", trimmed);
        }
        String namespace = trimmed.substring(0, colon);
        String path = trimmed.substring(colon + 1);
        if (namespace.isEmpty() || path.isEmpty()) {
            return null;
        }
        return new ResourceLocation(namespace, path);
    }

    public String getNamespace() {
        return namespace;
    }

    public String getPath() {
        return path;
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ResourceLocation location)) {
            return false;
        }
        return namespace.equals(location.namespace) && path.equals(location.path);
    }

    @Override
    public int hashCode() {
        return Objects.hash(namespace, path);
    }

    @Override
    public int compareTo(ResourceLocation other) {
        return toString().compareTo(other.toString());
    }
}
