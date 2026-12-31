package com.myhd2.hd2weapons.registry;

import com.myhd2.hd2weapons.HD2Weapons;
import com.myhd2.hd2weapons.stratagem.block.TemporaryLightBlock;
import com.myhd2.hd2weapons.stratagem.block.TemporaryLightBlockEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Blocks and block entities owned by HD2Weapons.
 * <p>
 * <b>这是本 mod 的第一个方块与第一个方块实体</b>（在它之前 mod 只有物品 / 实体 / 粒子）。
 * 引入它的原因见 {@link TemporaryLightBlock}：战备的落点照明需要一个
 * **会自己删掉的**光源方块 —— 用原版 {@code Blocks.LIGHT} 的话，
 * "什么时候撤"只能记在内存里，进程一崩就留下永久残留。
 * <p>
 * 它**不提供物品**（{@code noLootTable()} + 不注册 item）：这是纯粹的内部实现细节，
 * 玩家永远不该拿到它。
 */
public final class HD2WeaponBlocks {

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(Registries.BLOCK, HD2Weapons.MOD_ID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, HD2Weapons.MOD_ID);

    /**
     * 自毁光源方块。属性逐条都有理由：
     * <ul>
     *   <li>{@code replaceable()} —— 往那一格放方块会正常覆盖它（自然的退路）；</li>
     *   <li>{@code noCollission()} / {@code noOcclusion()} —— 不挡路、不挡光；</li>
     *   <li>{@code strength(0.0F)} —— 瞬间破坏，留一条人工兜底（隐形，但挖得到）；</li>
     *   <li>{@code lightLevel(...)} —— 满亮；</li>
     *   <li>{@code noLootTable()} —— 破坏不掉落任何东西；</li>
     *   <li>{@code pushReaction(DESTROY)} —— 活塞推它时直接销毁，不留一个被推走的僵尸光源。</li>
     * </ul>
     * 渲染形状由 {@code BaseEntityBlock} 默认给 {@code INVISIBLE}，所以不需要模型
     * （仍然给了一份 blockstate，避免"缺少 blockstate 定义"的告警）。
     */
    public static final DeferredHolder<Block, TemporaryLightBlock> TEMPORARY_LIGHT =
            BLOCKS.register("temporary_light", () -> new TemporaryLightBlock(
                    BlockBehaviour.Properties.of()
                            .replaceable()
                            .noCollission()
                            .noOcclusion()
                            .strength(0.0F)
                            .lightLevel(state -> TemporaryLightBlock.LIGHT_LEVEL)
                            .noLootTable()
                            .pushReaction(PushReaction.DESTROY)));

    /**
     * 光源方块的状态（到期时间）。
     * <p>
     * ⚠️ <b>正确写法是 {@code () -> Builder.of(...).build(null)}。</b>
     * 两个容易踩的点（都在这一行里，都是查过原版源码才定下来的）：
     * <ol>
     *   <li>{@code Builder.of(...)} 返回的是 {@code Builder<T>}，它**不是**
     *       {@code Supplier} —— 它有一个 {@code build(Type<?>)} 方法。
     *       原版自己的 {@code register} 内部就是 {@code builder.build(null)}；</li>
     *   <li>而 NeoForge 的 {@code DeferredRegister.register} 要的是
     *       {@code Supplier<? extends I>}，所以 lambda 里必须**调用 {@code build(null)}**
     *       把类型造出来。写成 {@code () -> Builder.of(...)}（返回 Builder）编译不过，
     *       写成 {@code Builder.of(...)}（返回 Builder 本身）也编译不过。</li>
     * </ol>
     */
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<TemporaryLightBlockEntity>>
            TEMPORARY_LIGHT_BE = BLOCK_ENTITIES.register("temporary_light",
                    () -> BlockEntityType.Builder
                            .of(TemporaryLightBlockEntity::new, TEMPORARY_LIGHT.get())
                            .build(null));

    private HD2WeaponBlocks() {
    }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
    }
}
