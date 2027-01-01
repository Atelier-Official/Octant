package cc.wecraft.octant.internal.economy;

import cc.wecraft.octant.api.economy.EconomyProvider;
import cc.wecraft.octant.api.economy.EconomyTransaction;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Vault 旧接口适配：一次覆盖所有“实现了 Vault Economy”的货币插件。
 *
 * <p>梦货币（DreamPoints）、点券（PlayerPoints）、CraftX 等都通过 Vault 暴露
 * 同一个 {@code net.milkbowl.vault.economy.Economy}，所以这里不按插件名分支，
 * 只读取 ServicesManager 里注册的实现，{@link #name()} 返回真实后端名。</p>
 *
 * <p>Vault 没有“直接设置余额”的接口，{@link #set} 会明确失败而不是用
 * “先全扣再存入”模拟，避免在扣款和入账之间留下不一致窗口。</p>
 */
public final class VaultEconomyProvider implements EconomyProvider {

    /** 配置与日志里的稳定 ID。 */
    public static final String ID = "vault";

    private static final String ECONOMY_TYPE = "net.milkbowl.vault.economy.Economy";
    private static final String DEFAULT_CURRENCY = "default";

    private final Logger logger;
    private Object economy;

    public VaultEconomyProvider(Logger logger) {
        this.logger = logger;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String name() {
        Object target = resolve();
        if (target == null) {
            return "Vault";
        }
        try {
            return String.valueOf(ReflectionSupport.invoke(target, "getName"));
        } catch (RuntimeException error) {
            return "Vault";
        }
    }

    @Override
    public boolean available() {
        return resolve() != null;
    }

    @Override
    public Set<String> currencies() {
        return Set.of(DEFAULT_CURRENCY);
    }

    @Override
    public String defaultCurrency() {
        return DEFAULT_CURRENCY;
    }

    @Override
    public int fractionalDigits(String currency) {
        Object target = resolve();
        if (target == null) {
            return 2;
        }
        try {
            Object digits = ReflectionSupport.invoke(target, "fractionalDigits");
            return digits instanceof Number number ? number.intValue() : 2;
        } catch (RuntimeException error) {
            return 2;
        }
    }

    @Override
    public double balance(UUID playerId, String currency) {
        Object target = resolve();
        if (target == null) {
            return 0;
        }
        try {
            Object value = ReflectionSupport.invoke(target, "getBalance", offline(playerId));
            return value instanceof Number number ? number.doubleValue() : 0;
        } catch (RuntimeException error) {
            logger.warning("Vault balance lookup failed for " + playerId + ": " + error.getMessage());
            return 0;
        }
    }

    @Override
    public boolean has(UUID playerId, String currency, double amount) {
        Object target = resolve();
        if (target == null) {
            return false;
        }
        try {
            Object value = ReflectionSupport.invoke(target, "has", offline(playerId), amount);
            if (value instanceof Boolean result) {
                return result;
            }
        } catch (RuntimeException error) {
            logger.fine("Vault has() failed, falling back to balance compare: " + error.getMessage());
        }
        return balance(playerId, currency) >= amount;
    }

    @Override
    public EconomyTransaction withdraw(UUID playerId, String currency, double amount, String reason) {
        Object target = resolve();
        if (target == null) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, "vault provider is not available");
        }
        if (!validAmount(amount)) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, "amount must be positive");
        }
        try {
            Object response = ReflectionSupport.invoke(target, "withdrawPlayer", offline(playerId), amount);
            return fromResponse(response, currency, amount, reason);
        } catch (RuntimeException error) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, message(error));
        }
    }

    @Override
    public EconomyTransaction deposit(UUID playerId, String currency, double amount, String reason) {
        Object target = resolve();
        if (target == null) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, "vault provider is not available");
        }
        if (!validAmount(amount)) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, "amount must be positive");
        }
        OfflinePlayer player = offline(playerId);
        ensureAccount(target, player);
        try {
            Object response = ReflectionSupport.invoke(target, "depositPlayer", player, amount);
            return fromResponse(response, currency, amount, reason);
        } catch (RuntimeException error) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, message(error));
        }
    }

    @Override
    public EconomyTransaction set(UUID playerId, String currency, double amount, String reason) {
        return EconomyTransaction.fail(ID, currency, amount, balance(playerId, currency),
                "vault provider has no direct set operation");
    }

    @Override
    public String format(String currency, double amount) {
        Object target = resolve();
        if (target == null) {
            return String.format("%,.2f", amount);
        }
        try {
            Object text = ReflectionSupport.invoke(target, "format", amount);
            return text instanceof String string ? string : String.valueOf(text);
        } catch (RuntimeException error) {
            return String.format("%,.2f", amount);
        }
    }

    @Override
    public void reload() {
        economy = null;
    }

    /** 惰性解析并缓存 provider；宿主被禁用或重载后自动重探。 */
    private Object resolve() {
        if (economy != null && stillEnabled(economy)) {
            return economy;
        }
        economy = null;
        Plugin vault = Bukkit.getPluginManager().getPlugin("Vault");
        if (vault == null || !vault.isEnabled()) {
            return null;
        }
        Class<?> economyType = ReflectionSupport.typeFrom(vault, ECONOMY_TYPE);
        Object provider = ReflectionSupport.service(economyType);
        if (provider != null) {
            economy = provider;
        }
        return economy;
    }

    private boolean stillEnabled(Object target) {
        try {
            Object enabled = ReflectionSupport.invoke(target, "isEnabled");
            return enabled instanceof Boolean value && value;
        } catch (RuntimeException error) {
            logger.fine("Vault provider does not expose isEnabled(): " + error.getMessage());
            return true;
        }
    }

    private void ensureAccount(Object target, OfflinePlayer player) {
        try {
            Object exists = ReflectionSupport.invoke(target, "hasAccount", player);
            if (exists instanceof Boolean value && value) {
                return;
            }
            ReflectionSupport.invoke(target, "createPlayerAccount", player);
        } catch (RuntimeException error) {
            logger.fine("Vault createPlayerAccount skipped: " + error.getMessage());
        }
    }

    private EconomyTransaction fromResponse(Object response, String currency, double amount, String reason) {
        if (response == null) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, "vault returned no response");
        }
        boolean success = Boolean.TRUE.equals(ReflectionSupport.invoke(response, "transactionSuccess"));
        Object balanceValue = ReflectionSupport.field(response, "balance");
        double balance = balanceValue instanceof Number number ? number.doubleValue() : Double.NaN;
        if (success) {
            logger.fine("Vault " + reason + " ok: " + amount + " (" + currency + ")");
            return EconomyTransaction.ok(ID, currency, amount, balance);
        }
        Object errorValue = ReflectionSupport.field(response, "errorMessage");
        String error = errorValue == null ? "transaction rejected" : String.valueOf(errorValue);
        return EconomyTransaction.fail(ID, currency, amount, balance, error);
    }

    private OfflinePlayer offline(UUID playerId) {
        return Bukkit.getOfflinePlayer(playerId);
    }

    private boolean validAmount(double amount) {
        return Double.isFinite(amount) && amount > 0;
    }

    private String message(RuntimeException error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
