package cc.wecraft.octant.api.economy;

import java.util.Set;
import java.util.UUID;

/**
 * 一个具体经济后端的适配器。
 *
 * <p>Octant 内置 Vault（覆盖 DreamPoints、CraftX 等一切实现 Vault 接口的货币）
 * 与 PlayerPoints（点券直连）两个实现。下游插件通常不需要直接使用本接口，
 * 而是调用 {@link EconomyService}；只有需要注册自定义货币时才实现并
 * {@code ServiceRegistry#register(EconomyProvider.class, provider)}。</p>
 *
 * <p>所有方法都必须在服务端主线程调用。后端返回失败时不要抛异常，
 * 统一返回 {@link EconomyTransaction#fail}，让调用方按“扣款失败”处理，
 * 避免一次余额查询把整个技能/任务栈炸掉。</p>
 */
public interface EconomyProvider {

    /** 稳定 ID，用于配置排序与日志，例如 {@code vault}、{@code playerpoints}。 */
    String id();

    /** 面向玩家的后端名，通常是宿主插件名，例如 {@code PlayerPoints}。 */
    String name();

    /**
     * 后端当前是否可用。
     *
     * <p>实现应每次实时探测（插件可后加载、可被禁用），不要只在构造时判断一次。</p>
     */
    boolean available();

    /** 支持的币种 ID；单币种后端返回 {@code Set.of("default")}，不返回空集合。 */
    Set<String> currencies();

    /** 默认币种 ID，必须在 {@link #currencies()} 内。 */
    String defaultCurrency();

    /** 该币种的小数位；点券类整数货币返回 0。 */
    int fractionalDigits(String currency);

    /** 余额；未知玩家返回 0。 */
    double balance(UUID playerId, String currency);

    /** 余额是否足够；实现应避免“先查余额再扣款”的竞态，尽量用后端原子判断。 */
    boolean has(UUID playerId, String currency, double amount);

    /** 扣款；余额不足返回失败而不是异常。 */
    EconomyTransaction withdraw(UUID playerId, String currency, double amount, String reason);

    /** 入账；账户不存在时实现应尝试创建（Vault 走 createPlayerAccount）。 */
    EconomyTransaction deposit(UUID playerId, String currency, double amount, String reason);

    /** 直接设置余额；后端不支持时返回失败并说明原因。 */
    EconomyTransaction set(UUID playerId, String currency, double amount, String reason);

    /** 按后端规则格式化金额，例如 {@code 1,024} 或 {@code $12.50}。 */
    String format(String currency, double amount);

    /** 清空缓存的宿主实例，下一次调用重新探测；插件重载后由服务统一触发。 */
    default void reload() {
        // 默认无缓存，无需处理。
    }
}
