package cc.wecraft.octant.api.item;

import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 统一物品服务。
 *
 * <p>业务层只持有 {@link ItemRef} 这种稳定引用，不直接依赖 MMOItems/Nexo/Oraxen
 * 等厂商类型；真正的 {@link ItemStack} 只在发放、扣除、显示名解析时由本服务
 * 在核心内构建。返回的 {@link ItemStack} 都是克隆，调用方可以安全修改。</p>
 *
 * <p>失败语义：{@code resolve/identify/create} 返回空；{@code give/take} 返回
 * {@code false}。{@code take()} 不足时整单失败，不做部分扣除。</p>
 */
public interface ItemService {

    /**
     * 解析配置或业务传入的物品键；来源未注册时返回空。
     */
    Optional<ItemRef> resolve(String key);

    /**
     * 识别一个物品堆；非自定义物品返回空，由调用方按原版路径处理。
     */
    Optional<ItemRef> identify(ItemStack item);

    /**
     * 构建一个物品堆；返回空表示来源不可用或 ID 不存在。
     */
    Optional<ItemStack> create(ItemRef ref);

    /**
     * 发放物品；背包满时多余部分掉落在玩家脚下。
     *
     * <p>兼容入口，只返回是否完成整单发放；需要审计入包/掉落数量时用
     * {@link #giveResult(UUID, ItemRef)}。</p>
     */
    boolean give(UUID playerId, ItemRef ref);

    /**
     * 发放物品并返回入包/掉落回执。
     *
     * <p>默认实现退回 {@link #give(UUID, ItemRef)} 的全有或全无语义；具体实现
     * 应覆盖本方法以报告真实的 {@code delivered}/{@code dropped}。</p>
     */
    default GiveResult giveResult(UUID playerId, ItemRef ref) {
        return give(playerId, ref) ? GiveResult.delivered(ref) : GiveResult.failed(ref);
    }

    /**
     * 从玩家背包（含盔甲与副手）扣除指定数量；数量不足时不修改背包。
     */
    boolean take(UUID playerId, ItemRef ref);

    /**
     * 解析显示名；构建失败时退回 {@link ItemRef#id()}。
     */
    String displayName(ItemRef ref);

    /**
     * 当前已装配的来源类型，按优先级从高到低。
     */
    List<ItemSourceKind> sources();

    /**
     * 追加一个来源适配器；后注册的同优先级 provider 排在后面。
     */
    void register(ItemSourceProvider provider);
}
