package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * 数据仓储的主线程断言。
 *
 * <p>仓储缓存与待落盘队列不是线程安全的，契约只允许主服务器线程调用；
 * 写盘本身仍由 {@link SimpleDataService} 的单写线程异步完成。本类在每个公共
 * 入口做一次低开销判断：生产默认 {@code warn}（同一目标只告警一次），
 * 可配置为 {@code strict} 直接抛 {@link IllegalStateException}，或 {@code off}
 * 关闭断言。单测/离线工具可注入主线程判定器强制启用。</p>
 */
final class DataThreadGuard {

    enum Mode {
        OFF("off"),
        WARN("warn"),
        STRICT("strict");

        private final String id;

        Mode(String id) {
            this.id = id;
        }

        String id() {
            return id;
        }
    }

    private final Mode mode;
    private final BooleanSupplier primaryThread;
    private final Logger logger;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    DataThreadGuard(Mode mode, BooleanSupplier primaryThread, Logger logger) {
        this.mode = mode;
        this.primaryThread = primaryThread;
        this.logger = logger;
    }

    static Mode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new DataException("thread-check must be off, warn or strict, got blank");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (Mode mode : Mode.values()) {
            if (mode.id.equals(normalized)) {
                return mode;
            }
        }
        throw new DataException("thread-check must be off, warn or strict, got " + raw);
    }

    Mode mode() {
        return mode;
    }

    void check(String method, DataDomain domain, String repository) {
        if (mode == Mode.OFF) {
            return;
        }
        boolean onPrimary;
        try {
            onPrimary = primaryThread.getAsBoolean();
        } catch (RuntimeException | LinkageError error) {
            // 判定器本身异常时不把正常调用拦死；生产实现的 Bukkit.isPrimaryThread 不会走到这里。
            onPrimary = true;
        }
        if (onPrimary) {
            return;
        }
        String target = domain.namespace() + "/" + repository;
        String message = "Data repository " + target + " " + method
                + "() called from non-primary thread '" + Thread.currentThread().getName()
                + "'; Repository/PlayerDataStore/DataStore are not thread-safe and must be used"
                + " on the primary server thread (modules/data.yml thread-check=" + mode.id() + ")";
        if (mode == Mode.STRICT) {
            throw new IllegalStateException(message);
        }
        if (warned.add(target)) {
            logger.warning(message + "; further violations for this repository will not be logged");
        }
    }
}
