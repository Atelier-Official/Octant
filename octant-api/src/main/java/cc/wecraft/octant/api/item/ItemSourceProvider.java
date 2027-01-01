package cc.wecraft.octant.api.item;

import org.bukkit.inventory.ItemStack;

import java.util.Optional;

/**
 * 单个物品来源的适配器。
 *
 * <p>实现类由 {@code item} 模块按插件存在性自动装配，下游通常不需要自己实现；
 * 如果确有私有物品库，可以实现本接口并通过 {@link ItemService#register(ItemSourceProvider)}
 * 追加。provider 的 {@code identify/create} 不应把异常抛给业务层，失败一律返回
 * {@link Optional#empty()}，由服务层决定是否降级。</p>
 *
 * <p>线程模型：所有方法都可能在主线程调用；实现不得阻塞，也不得把返回的
 * {@link ItemStack} 直接交给调用方修改，服务层会克隆。</p>
 */
public interface ItemSourceProvider {

    /** 来源类型，用于诊断。 */
    ItemSourceKind kind();

    /** 优先级，数值越大越先参与识别。 */
    default int priority() {
        return 100;
    }

    /** 该 provider 是否负责这个来源命名空间。 */
    boolean supports(String namespace);

    /**
     * 识别一个物品堆；返回空表示“不是本来源的物品”。
     */
    Optional<ItemRef> identify(ItemStack item);

    /**
     * 创建一个物品堆；返回空表示当前服务端无法构建（缺少插件、ID 不存在等）。
     */
    Optional<ItemStack> create(ItemRef ref);
}
