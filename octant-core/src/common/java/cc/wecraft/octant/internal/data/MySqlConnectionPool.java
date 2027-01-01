package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.DataException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MySQL 使用的固定大小连接池。
 *
 * <p>这里不引 HikariCP：data 模块的连接需求只有“固定上限 + 借还 + 失效
 * 重建”，用 JDK 自带并发结构就够了，也避免再给下游增加一个必须重定位的
 * 第三方依赖。连接由 MySQL 驱动创建，池只负责生命周期。</p>
 */
final class MySqlConnectionPool implements AutoCloseable {

    private final String url;
    private final Properties properties;
    private final int maxSize;
    private final long borrowTimeoutMillis;
    private final BlockingQueue<Connection> idle = new LinkedBlockingQueue<>();
    private final Set<Connection> all = ConcurrentHashMap.newKeySet();
    private final AtomicInteger size = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    MySqlConnectionPool(String url, Properties properties, int maxSize, long borrowTimeoutMillis) {
        if (maxSize < 1 || maxSize > 32) {
            throw new DataException("mysql.pool-size must be 1..32, got " + maxSize);
        }
        this.url = url;
        this.properties = new Properties();
        this.properties.putAll(properties);
        this.maxSize = maxSize;
        this.borrowTimeoutMillis = Math.max(1000L, borrowTimeoutMillis);
    }

    Connection borrow() {
        while (!closed.get()) {
            Connection available = idle.poll();
            if (available != null) {
                if (usable(available)) {
                    return available;
                }
                discard(available);
                continue;
            }

            int current = size.get();
            if (current < maxSize && size.compareAndSet(current, current + 1)) {
                try {
                    Connection created = DriverManager.getConnection(url, properties);
                    all.add(created);
                    return created;
                } catch (SQLException error) {
                    size.decrementAndGet();
                    throw new DataException("failed to open MySQL connection: " + safeUrl(), error);
                }
            }

            try {
                Connection waited = idle.poll(borrowTimeoutMillis, TimeUnit.MILLISECONDS);
                if (waited != null) {
                    if (usable(waited)) {
                        return waited;
                    }
                    discard(waited);
                    continue;
                }
                throw new DataException("timed out waiting for a MySQL connection after "
                        + borrowTimeoutMillis + "ms");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new DataException("interrupted while waiting for a MySQL connection", error);
            }
        }
        throw new DataException("MySQL connection pool is closed");
    }

    void release(Connection connection) {
        if (connection == null) {
            return;
        }
        // release 不做 isValid：单写线程每次落库都发一次 SELECT 1 会把网络
        // 往返带进写路径；失效连接留到下次 borrow 时统一校验并剔除。
        if (closed.get()) {
            discard(connection);
            return;
        }
        if (!idle.offer(connection)) {
            discard(connection);
        }
    }

    private boolean usable(Connection connection) {
        try {
            return !connection.isClosed() && connection.isValid(1);
        } catch (SQLException error) {
            return false;
        }
    }

    /** 事务失败/连接状态不确定时丢弃物理连接，让下次 borrow 重建。 */
    void invalidate(Connection connection) {
        if (connection != null) {
            discard(connection);
        }
    }

    private void discard(Connection connection) {
        if (all.remove(connection)) {
            size.decrementAndGet();
        }
        closeQuietly(connection);
    }

    /** 诊断用；不含账号密码。 */
    String safeUrl() {
        return url.replaceAll("(?i)(password=)[^&]*", "$1***");
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (Connection connection : idle) {
            closeQuietly(connection);
        }
        idle.clear();
        for (Connection connection : all) {
            closeQuietly(connection);
        }
        all.clear();
        size.set(0);
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // 关闭失败不改变根因；连接会由 MySQL 服务端超时回收。
        }
    }
}
