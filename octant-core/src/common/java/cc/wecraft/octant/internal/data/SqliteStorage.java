package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * SQLite 存储实现。
 *
 * <p>保留原来的单连接 + PRAGMA 白名单策略。连接只在写线程和读路径之间
 * 共享，所有 JDBC 操作都在 {@code connectionLock} 内完成；读路径的短暂
 * 阻塞仍是 P1 的已知限制。</p>
 */
final class SqliteStorage implements DataStorage {

    private static final int SCHEMA_VERSION = 1;

    private static final String UPSERT_SQL = """
            INSERT INTO octant_entries(domain, repository, entry_id, payload, updated_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(domain, repository, entry_id)
            DO UPDATE SET payload = excluded.payload, updated_at = excluded.updated_at
            """;

    private static final String DELETE_SQL = "DELETE FROM octant_entries "
            + "WHERE domain = ? AND repository = ? AND entry_id = ?";

    private final Path databaseFile;
    private final Connection connection;
    private final Object connectionLock = new Object();

    SqliteStorage(Path dataFolder, ConfigFile config) {
        String configuredFile = config.getString("sqlite.file", "data/octant.db");
        Path root = dataFolder.toAbsolutePath().normalize();
        Path file = root.resolve(configuredFile).normalize();
        if (!file.startsWith(root)) {
            throw new DataException("sqlite.file must stay inside the Octant data folder: " + configuredFile);
        }
        this.databaseFile = file;

        try {
            Files.createDirectories(file.getParent());
            // 服务端通常自带 org.xerial:sqlite-jdbc；这里显式加载是为了在驱动缺失时
            // 给出“库加载器/离线包”的明确错误，而不是在第一次查询时才抛 NoClassDefFound。
            Class.forName("org.sqlite.JDBC");
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        } catch (ClassNotFoundException error) {
            throw new DataException("SQLite JDBC driver not found; install sqlite-jdbc "
                    + "or use the Octant offline libraries package", error);
        } catch (SQLException | IOException error) {
            throw new DataException("failed to open SQLite database: " + file, error);
        }

        applyPragmas(config);
    }

    private void applyPragmas(ConfigFile config) {
        long busyTimeout = config.getDuration("sqlite.busy-timeout", Duration.ofSeconds(5)).toMillis();
        String journal = config.getString("sqlite.journal-mode", "WAL");
        String synchronous = config.getString("sqlite.synchronous", "NORMAL");
        synchronized (connectionLock) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA busy_timeout = " + Math.max(0, busyTimeout));
                statement.execute("PRAGMA journal_mode = " + safePragma(journal, "WAL"));
                statement.execute("PRAGMA synchronous = " + safePragma(synchronous, "NORMAL"));
            } catch (SQLException error) {
                throw new DataException("failed to apply SQLite PRAGMA", error);
            }
        }
    }

    /**
     * 只允许白名单值进入 PRAGMA 语句。
     *
     * <p>PRAGMA 不能用参数占位符（不同驱动支持不一致），所以必须拒绝配置
     * 里的任意字符串，避免把服主输入拼进 SQL。</p>
     */
    private static String safePragma(String value, String fallback) {
        String normalized = value == null ? fallback : value.trim().toUpperCase();
        return switch (normalized) {
            case "WAL", "DELETE", "TRUNCATE", "PERSIST", "MEMORY", "OFF",
                 "NORMAL", "FULL", "EXTRA" -> normalized;
            default -> fallback;
        };
    }

    @Override
    public String description() {
        return "sqlite " + databaseFile;
    }

    Path databaseFile() {
        return databaseFile;
    }

    @Override
    public void migrate() {
        synchronized (connectionLock) {
            try {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("""
                            CREATE TABLE IF NOT EXISTS octant_schema (
                                version INTEGER NOT NULL
                            )
                            """);
                    statement.execute("""
                            CREATE TABLE IF NOT EXISTS octant_entries (
                                domain TEXT NOT NULL,
                                repository TEXT NOT NULL,
                                entry_id TEXT NOT NULL,
                                payload TEXT NOT NULL,
                                updated_at INTEGER NOT NULL,
                                PRIMARY KEY (domain, repository, entry_id)
                            )
                            """);
                }
                int version = currentSchemaVersion();
                if (version == 0) {
                    try (PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO octant_schema(version) VALUES (?)")) {
                        statement.setInt(1, SCHEMA_VERSION);
                        statement.executeUpdate();
                    }
                    version = SCHEMA_VERSION;
                }
                if (version != SCHEMA_VERSION) {
                    throw new DataException("unsupported data schema version: " + version
                            + " (expected " + SCHEMA_VERSION + ")");
                }
            } catch (SQLException error) {
                throw new DataException("failed to migrate SQLite schema", error);
            }
        }
    }

    private int currentSchemaVersion() throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT version FROM octant_schema ORDER BY version DESC LIMIT 1")) {
            return result.next() ? result.getInt(1) : 0;
        }
    }

    @Override
    public Optional<String> readEntry(DataDomain domain, String repository, String entryId) {
        return query("SELECT payload FROM octant_entries "
                        + "WHERE domain = ? AND repository = ? AND entry_id = ?",
                statement -> {
                    statement.setString(1, domain.namespace());
                    statement.setString(2, repository);
                    statement.setString(3, entryId);
                    try (ResultSet result = statement.executeQuery()) {
                        return result.next() ? Optional.of(result.getString(1)) : Optional.empty();
                    }
                });
    }

    @Override
    public List<SimpleDataService.Row> readRepository(DataDomain domain, String repository) {
        return query("SELECT entry_id, payload FROM octant_entries "
                        + "WHERE domain = ? AND repository = ? ORDER BY entry_id",
                statement -> {
                    statement.setString(1, domain.namespace());
                    statement.setString(2, repository);
                    List<SimpleDataService.Row> rows = new ArrayList<>();
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            rows.add(new SimpleDataService.Row(result.getString(1), result.getString(2)));
                        }
                    }
                    return rows;
                });
    }

    @Override
    public void writeEntry(DataDomain domain, String repository, String entryId, String payload) {
        execute(UPSERT_SQL, domain.namespace(), repository, entryId, payload, System.currentTimeMillis());
    }

    @Override
    public void deleteEntry(DataDomain domain, String repository, String entryId) {
        execute(DELETE_SQL, domain.namespace(), repository, entryId);
    }

    /**
     * 多条写/删在同一个 SQLite 事务内提交：要么整批落盘，要么整批回滚。
     * 单条操作仍走原来的 auto-commit 路径，保持已有崩溃语义与错误消息。
     */
    @Override
    public void writeBatch(List<DataStorage.WriteOperation> operations) {
        if (operations.isEmpty()) {
            return;
        }
        if (operations.size() == 1) {
            DataStorage.WriteOperation operation = operations.get(0);
            if (operation.delete()) {
                deleteEntry(operation.domain(), operation.repository(), operation.entryId());
            } else {
                writeEntry(operation.domain(), operation.repository(), operation.entryId(), operation.payload());
            }
            return;
        }
        synchronized (connectionLock) {
            try {
                connection.setAutoCommit(false);
                try (PreparedStatement upsert = connection.prepareStatement(UPSERT_SQL);
                     PreparedStatement delete = connection.prepareStatement(DELETE_SQL)) {
                    long now = System.currentTimeMillis();
                    for (DataStorage.WriteOperation operation : operations) {
                        if (operation.delete()) {
                            bind(delete, operation.domain().namespace(), operation.repository(),
                                    operation.entryId());
                            delete.executeUpdate();
                        } else {
                            bind(upsert, operation.domain().namespace(), operation.repository(),
                                    operation.entryId(), operation.payload(), now);
                            upsert.executeUpdate();
                        }
                    }
                }
                connection.commit();
            } catch (SQLException error) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    error.addSuppressed(rollbackError);
                }
                throw new DataException("SQLite batch write failed", error);
            } finally {
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException ignored) {
                    // 连接已损坏时由后续操作继续报错；这里不掩盖原始异常。
                }
            }
        }
    }

    private void execute(String sql, Object... arguments) {
        synchronized (connectionLock) {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, arguments);
                statement.executeUpdate();
            } catch (SQLException error) {
                throw new DataException("SQLite write failed: " + sql, error);
            }
        }
    }

    private <T> T query(String sql, SqlReader<T> reader) {
        synchronized (connectionLock) {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                return reader.read(statement);
            } catch (SQLException error) {
                throw new DataException("SQLite read failed: " + sql, error);
            }
        }
    }

    private static void bind(PreparedStatement statement, Object... arguments) throws SQLException {
        for (int index = 0; index < arguments.length; index++) {
            statement.setObject(index + 1, arguments[index]);
        }
    }

    @Override
    public void close() {
        synchronized (connectionLock) {
            try {
                connection.close();
            } catch (SQLException error) {
                throw new DataException("failed to close SQLite connection", error);
            }
        }
    }

    /** 一次仓储查询的原始行。 */
    @FunctionalInterface
    private interface SqlReader<T> {
        T read(PreparedStatement statement) throws SQLException;
    }
}
