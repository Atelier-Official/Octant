package cc.wecraft.octant.api.economy;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 统一经济门面：下游只依赖本接口，不再各自写 Vault/PlayerPoints 的探测代码。
 *
 * <p>多个后端同时存在时按配置顺序选第一个可用的作为 active；余额、扣款、
 * 入账都落到 active 上。没有可用后端时 {@link #available()} 返回 {@code false}，
 * 所有写操作返回失败，不抛异常——业务可以照常启动，只是收费功能降级。</p>
 *
 * <p>线程模型：主线程调用。不要在异步线程里直接扣款，PlayerPoints 与部分
 * Vault 实现内部虽然异步，但“先查后扣”的业务判断仍在主线程完成更安全。</p>
 */
public interface EconomyService {

    /** 是否存在可用后端。 */
    boolean available();

    /** 已探测到的全部后端（含不可用项），按配置顺序。 */
    List<EconomyProvider> providers();

    /** 当前生效的后端；不可用时返回 {@code null}。 */
    EconomyProvider active();

    /** 当前后端 ID；不可用时返回 {@code "none"}。 */
    default String activeId() {
        EconomyProvider provider = active();
        return provider == null ? "none" : provider.id();
    }

    /** 当前后端的面向玩家名称；不可用时返回 {@code "none"}。 */
    default String activeName() {
        EconomyProvider provider = active();
        return provider == null ? "none" : provider.name();
    }

    /** 当前后端的默认币种；不可用时返回 {@code "default"}。 */
    default String defaultCurrency() {
        EconomyProvider provider = active();
        return provider == null ? "default" : provider.defaultCurrency();
    }

    /** 当前后端支持的币种；不可用时返回空集合。 */
    default Set<String> currencies() {
        EconomyProvider provider = active();
        return provider == null ? Set.of() : provider.currencies();
    }

    /** 默认币种下的小数位；不可用时返回 2。 */
    default int fractionalDigits() {
        EconomyProvider provider = active();
        return provider == null ? 2 : provider.fractionalDigits(provider.defaultCurrency());
    }

    /** 默认币种余额；没有后端时返回 0。 */
    default double balance(UUID playerId) {
        return balance(playerId, defaultCurrency());
    }

    /** 指定币种余额；没有后端或后端不支持该币种时返回 0。 */
    double balance(UUID playerId, String currency);

    /** 默认币种下是否够扣。 */
    default boolean has(UUID playerId, double amount) {
        return has(playerId, defaultCurrency(), amount);
    }

    boolean has(UUID playerId, String currency, double amount);

    /** 默认币种扣款。 */
    default EconomyTransaction withdraw(UUID playerId, double amount, String reason) {
        return withdraw(playerId, defaultCurrency(), amount, reason);
    }

    EconomyTransaction withdraw(UUID playerId, String currency, double amount, String reason);

    /** 默认币种入账。 */
    default EconomyTransaction deposit(UUID playerId, double amount, String reason) {
        return deposit(playerId, defaultCurrency(), amount, reason);
    }

    EconomyTransaction deposit(UUID playerId, String currency, double amount, String reason);

    /** 默认币种直接设余额。 */
    default EconomyTransaction set(UUID playerId, double amount, String reason) {
        return set(playerId, defaultCurrency(), amount, reason);
    }

    EconomyTransaction set(UUID playerId, String currency, double amount, String reason);

    /** 默认币种格式化。 */
    default String format(double amount) {
        return format(defaultCurrency(), amount);
    }

    String format(String currency, double amount);

    /** 重新探测后端（插件后加载/热插拔后调用）；已有引用保持有效。 */
    void reload();
}
