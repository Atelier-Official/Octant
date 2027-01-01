package cc.wecraft.octant.internal.economy;

import cc.wecraft.octant.api.economy.EconomyProvider;
import cc.wecraft.octant.api.economy.EconomyTransaction;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * 点券（PlayerPoints）直连适配。
 *
 * <p>PlayerPoints 虽然也实现了 Vault 层，但一台服务器可能同时装 DreamPoints
 * 与 PlayerPoints，而 Vault 一次只桥接一个；点券这种“商城专用货币”必须能
 * 单独扣，所以这里走 {@code PlayerPoints#getAPI()} 直连。</p>
 *
 * <p>点券是整数货币：小数金额会被拒绝而不是四舍五入，避免业务按 0.5 点券
 * 扣款时出现静默偏差。</p>
 */
public final class PlayerPointsProvider implements EconomyProvider {

    /** 配置与日志里的稳定 ID。 */
    public static final String ID = "playerpoints";

    private static final String PLUGIN_NAME = "PlayerPoints";
    private static final String CURRENCY = "points";

    private final Logger logger;
    private Object api;

    public PlayerPointsProvider(Logger logger) {
        this.logger = logger;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String name() {
        return PLUGIN_NAME;
    }

    @Override
    public boolean available() {
        return resolve() != null;
    }

    @Override
    public Set<String> currencies() {
        return Set.of(CURRENCY);
    }

    @Override
    public String defaultCurrency() {
        return CURRENCY;
    }

    @Override
    public int fractionalDigits(String currency) {
        return 0;
    }

    @Override
    public double balance(UUID playerId, String currency) {
        Object target = resolve();
        if (target == null) {
            return 0;
        }
        try {
            Object value = ReflectionSupport.invoke(target, "look", playerId);
            return value instanceof Number number ? number.doubleValue() : 0;
        } catch (RuntimeException error) {
            logger.warning("PlayerPoints look failed for " + playerId + ": " + error.getMessage());
            return 0;
        }
    }

    @Override
    public boolean has(UUID playerId, String currency, double amount) {
        return balance(playerId, currency) >= amount;
    }

    @Override
    public EconomyTransaction withdraw(UUID playerId, String currency, double amount, String reason) {
        Object target = resolve();
        if (target == null) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN,
                    "playerpoints provider is not available");
        }
        if (!validPoints(amount)) {
            return EconomyTransaction.fail(ID, currency, amount, balance(playerId, currency),
                    "playerpoints requires a positive integer amount");
        }
        double current = balance(playerId, currency);
        if (current < amount) {
            return EconomyTransaction.fail(ID, currency, amount, current, "insufficient points");
        }
        try {
            Object taken = ReflectionSupport.invoke(target, "take", playerId, (int) amount);
            boolean success = Boolean.TRUE.equals(taken);
            double after = balance(playerId, currency);
            if (success) {
                logger.fine("PlayerPoints take ok: " + (int) amount + " for " + playerId);
                return EconomyTransaction.ok(ID, currency, amount, after);
            }
            return EconomyTransaction.fail(ID, currency, amount, after, "take rejected");
        } catch (RuntimeException error) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, message(error));
        }
    }

    @Override
    public EconomyTransaction deposit(UUID playerId, String currency, double amount, String reason) {
        Object target = resolve();
        if (target == null) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN,
                    "playerpoints provider is not available");
        }
        if (!validPoints(amount)) {
            return EconomyTransaction.fail(ID, currency, amount, balance(playerId, currency),
                    "playerpoints requires a positive integer amount");
        }
        try {
            Object given = ReflectionSupport.invoke(target, "give", playerId, (int) amount);
            boolean success = Boolean.TRUE.equals(given);
            double after = balance(playerId, currency);
            if (success) {
                logger.fine("PlayerPoints give ok: " + (int) amount + " for " + playerId);
                return EconomyTransaction.ok(ID, currency, amount, after);
            }
            return EconomyTransaction.fail(ID, currency, amount, after, "give rejected");
        } catch (RuntimeException error) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, message(error));
        }
    }

    @Override
    public EconomyTransaction set(UUID playerId, String currency, double amount, String reason) {
        Object target = resolve();
        if (target == null) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN,
                    "playerpoints provider is not available");
        }
        if (!validPoints(amount)) {
            return EconomyTransaction.fail(ID, currency, amount, balance(playerId, currency),
                    "playerpoints requires a positive integer amount");
        }
        try {
            Object applied = ReflectionSupport.invoke(target, "set", playerId, (int) amount);
            boolean success = Boolean.TRUE.equals(applied);
            double after = balance(playerId, currency);
            if (success) {
                return EconomyTransaction.ok(ID, currency, amount, after);
            }
            return EconomyTransaction.fail(ID, currency, amount, after, "set rejected");
        } catch (RuntimeException error) {
            return EconomyTransaction.fail(ID, currency, amount, Double.NaN, message(error));
        }
    }

    @Override
    public String format(String currency, double amount) {
        return String.format("%,d", Math.round(amount));
    }

    @Override
    public void reload() {
        api = null;
    }

    private Object resolve() {
        if (api != null) {
            Plugin owner = Bukkit.getPluginManager().getPlugin(PLUGIN_NAME);
            if (owner != null && owner.isEnabled()) {
                return api;
            }
            api = null;
        }
        Plugin owner = Bukkit.getPluginManager().getPlugin(PLUGIN_NAME);
        if (owner == null || !owner.isEnabled()) {
            return null;
        }
        try {
            api = ReflectionSupport.invoke(owner, "getAPI");
        } catch (RuntimeException error) {
            logger.fine("PlayerPoints API is not ready: " + error.getMessage());
            api = null;
        }
        return api;
    }

    private boolean validPoints(double amount) {
        return Double.isFinite(amount) && amount > 0 && amount == Math.rint(amount);
    }

    private String message(RuntimeException error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
