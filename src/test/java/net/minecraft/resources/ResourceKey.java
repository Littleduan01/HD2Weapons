package net.minecraft.resources;

/**
 * 离线自测用的 {@code ResourceKey} 替身（见 {@link ResourceLocation} 的说明）。
 * <p>
 * 被测代码只把它当作"指向某个维度的一个不可变句柄"来存和取，
 * 因此这里只需要能构造、能取值、能比较。
 */
public final class ResourceKey<T> {

    private final String id;

    private ResourceKey(String id) {
        this.id = id;
    }

    public static <T> ResourceKey<T> create(String id) {
        return new ResourceKey<>(id);
    }

    public String id() {
        return id;
    }

    @Override
    public String toString() {
        return id;
    }
}
