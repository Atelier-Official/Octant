package cc.wecraft.octant.internal.economy;

import cc.wecraft.octant.api.economy.EconomyProvider;
import cc.wecraft.octant.api.economy.EconomyService;
import cc.wecraft.octant.api.economy.EconomyTransaction;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * 统一经济门面实现：按配置顺序挑第一个可用后端，其余调用全部委派。
 *
 * <p>没有后端时不抛异常：余额返回 0、写操作返回失败。这样下游可以照常
 * 启用，只在真正收费时拿到 {@code no economy provider}，不会因为测试服
 * 没装经济插件就整条链路起不来。</p>
 */
public final class SimpleEconomyService implements EconomyService {

    private final List<EconomyProvider> providers;
    private final List<String> preferred;
    private final Logger logger;

    /**
     * @param providers 已构造的后端，顺序即默认优先级
     * @param preferred 配置里的优先级 ID 列表；为空时使用传入顺序
     */
    public SimpleEconomyService(List<EconomyProvider> providers, List<String> preferred, Logger logger) {
        this.providers = List.copyOf(providers);
        this.preferred = List.copyOf(preferred);
        this.logger = logger;
    }

    @Override
    public boolean available() {
        return active() != null;
    }

    @Override
    public List<EconomyProvider> providers() {
        return providers;
    }

    @Override
    public EconomyProvider active() {
        if (preferred.isEmpty()) {
            for (EconomyProvider provider : providers) {
                if (provider.available()) {
                    return provider;
                }
            }
            return null;
        }
        for (String id : preferred) {
            for (EconomyProvider provider : providers) {
                if (provider.id().equals(id) && provider.available()) {
                    return provider;
                }
            }
        }
        for (EconomyProvider provider : providers) {
            if (provider.available()) {
                return provider;
            }
        }
        return null;
    }

    @Override
    public double balance(UUID playerId, String currency) {
        EconomyProvider provider = active();
        if (provider == null || !provider.currencies().contains(currency)) {
            return 0;
        }
        return provider.balance(playerId, currency);
    }

    @Override
    public boolean has(UUID playerId, String currency, double amount) {
        EconomyProvider provider = active();
        return provider != null && provider.currencies().contains(currency)
                && provider.has(playerId, currency, amount);
    }

    @Override
    public EconomyTransaction withdraw(UUID playerId, String currency, double amount, String reason) {
        EconomyProvider provider = active();
        if (provider == null) {
            return EconomyTransaction.fail("none", currency, amount, Double.NaN, "no economy provider");
        }
        if (!provider.currencies().contains(currency)) {
            return EconomyTransaction.fail(provider.id(), currency, amount, Double.NaN,
                    "currency not supported: " + currency);
        }
        return provider.withdraw(playerId, currency, amount, reason);
    }

    @Override
    public EconomyTransaction deposit(UUID playerId, String currency, double amount, String reason) {
        EconomyProvider provider = active();
        if (provider == null) {
            return EconomyTransaction.fail("none", currency, amount, Double.NaN, "no economy provider");
        }
        if (!provider.currencies().contains(currency)) {
            return EconomyTransaction.fail(provider.id(), currency, amount, Double.NaN,
                    "currency not supported: " + currency);
        }
        return provider.deposit(playerId, currency, amount, reason);
    }

    @Override
    public EconomyTransaction set(UUID playerId, String currency, double amount, String reason) {
        EconomyProvider provider = active();
        if (provider == null) {
            return EconomyTransaction.fail("none", currency, amount, Double.NaN, "no economy provider");
        }
        if (!provider.currencies().contains(currency)) {
            return EconomyTransaction.fail(provider.id(), currency, amount, Double.NaN,
                    "currency not supported: " + currency);
        }
        return provider.set(playerId, currency, amount, reason);
    }

    @Override
    public String format(String currency, double amount) {
        EconomyProvider provider = active();
        if (provider == null || !provider.currencies().contains(currency)) {
            return String.format(Locale.ROOT, "%,.2f", amount);
        }
        return provider.format(currency, amount);
    }

    @Override
    public void reload() {
        for (EconomyProvider provider : providers) {
            provider.reload();
        }
        EconomyProvider active = active();
        logger.info("Economy reloaded: active=" + (active == null ? "none" : active.name()));
    }

    /** 启动日志用的一行摘要：`vault:DreamPoints=up, playerpoints=down`。 */
    public String describe() {
        StringBuilder text = new StringBuilder();
        for (EconomyProvider provider : providers) {
            if (!text.isEmpty()) {
                text.append(", ");
            }
            text.append(provider.id()).append(':').append(provider.name())
                    .append('=').append(provider.available() ? "up" : "down");
        }
        return text.isEmpty() ? "none" : text.toString();
    }

    /** 当前币种集合，用于日志与诊断。 */
    public Set<String> activeCurrencies() {
        EconomyProvider provider = active();
        return provider == null ? Set.of() : provider.currencies();
    }
}
