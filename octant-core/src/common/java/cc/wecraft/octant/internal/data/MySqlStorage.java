package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * MySQL 存储实现。
 *
 * <p>和 SQLite 共享同一套缓存/写队列语义，差别只在连接和 SQL 方言。
 * 表名由 {@code mysql.table-prefix} 控制；数据库不存在时可选择自动创建，
 * 但默认仍要求连接账号有建库权限。连接池是固定上限的轻量实现，不引
 * HikariCP，避免给下游再加一个需要重定位的依赖。</p>
 */
final class MySqlStorage implements DataStorage {

    private static final int SCHEMA_VERSION = 1;

    private final String host;
    private final int port;
    private final String database;
    private final String tablePrefix;
    private final String schemaTable;
    private final String entriesTable;
    private final MySqlConnectionPool pool;
    private final String description;

    MySqlStorage(ConfigFile config) {
        MySqlSettings settings = MySqlSettings.from(config);
        this.host = settings.host();
        this.port = settings.port();
        this.database = settings.database();
        this.tablePrefix = settings.tablePrefix();
        this.schemaTable = tableName(tablePrefix, "schema");
        this.entriesTable = tableName(tablePrefix, "entries");

        try {
            // 和 SQLite 一样显式加载：驱动缺失时在启动期给出明确错误，
            // 而不是等第一次 save 才出现 NoClassDefFoundError。
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException error) {
            throw new DataException("MySQL JDBC driver not found; install mysql-connector-j "
                    + "or use the Octant offline libraries package", error);
        }

        Properties properties = new Properties();
        properties.setProperty("user", settings.username());
        properties.setProperty("password", settings.password());
        properties.setProperty("connectTimeout", Long.toString(settings.connectTimeoutMillis()));
        properties.setProperty("socketTimeout", Long.toString(settings.socketTimeoutMillis()));
        properties.setProperty("sslMode", settings.useSsl() ? "REQUIRED" : "DISABLED");
        properties.setProperty("allowPublicKeyRetrieval", Boolean.toString(!settings.useSsl()));
        properties.setProperty("useUnicode", "true");
        properties.setProperty("characterEncoding", "utf8");
        properties.setProperty("serverTimezone", "UTC");
        properties.setProperty("rewriteBatchedStatements", "true");

        String databaseUrl = jdbcUrl(host, port, database, settings.useSsl(),
                settings.connectTimeoutMillis(), settings.socketTimeoutMillis());
        if (settings.createDatabase()) {
            createDatabaseIfMissing(host, port, database, settings, properties);
        }
        this.pool = new MySqlConnectionPool(databaseUrl, properties,
                settings.poolSize(), settings.connectTimeoutMillis() + 5000L);
        this.description = "mysql " + host + ":" + port + "/" + database
                + " (pool=" + settings.poolSize() + ", prefix=" + tablePrefix + ")";
    }

    private static void createDatabaseIfMissing(String host, int port, String database,
                                                MySqlSettings settings, Properties properties) {
        String serverUrl = jdbcUrl(host, port, null, settings.useSsl(),
                settings.connectTimeoutMillis(), settings.socketTimeoutMillis());
        try (Connection connection = DriverManager.getConnection(serverUrl, properties)) {
            // 先查再建：只拥有目标库权限、没有 CREATE DATABASE 权限的账号也能正常启动。
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME = ?")) {
                query.setString(1, database);
                try (ResultSet result = query.executeQuery()) {
                    if (result.next()) {
                        return;
                    }
                }
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE IF NOT EXISTS `" + database + "` "
                        + "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            }
        } catch (SQLException error) {
            throw new DataException("failed to create/check MySQL database " + database
                    + "; create it manually or grant CREATE DATABASE, "
                    + "or set mysql.create-database: false", error);
        }
    }

    private static String jdbcUrl(String host, int port, String database,
                                  boolean useSsl, long connectTimeoutMillis,
                                  long socketTimeoutMillis) {
        StringBuilder url = new StringBuilder("jdbc:mysql://")
                .append(host).append(':').append(port).append('/');
        if (database != null) {
            url.append(database);
        }
        url.append("?useUnicode=true&characterEncoding=utf8")
                .append("&connectTimeout=").append(connectTimeoutMillis)
                .append("&socketTimeout=").append(socketTimeoutMillis)
                .append("&serverTimezone=UTC")
                .append("&sslMode=").append(useSsl ? "REQUIRED" : "DISABLED")
                .append("&allowPublicKeyRetrieval=").append(!useSsl);
        return url.toString();
    }

    private static String tableName(String prefix, String suffix) {
        String name = prefix + suffix;
        if (name.length() > 64) {
            throw new DataException("mysql.table-prefix is too long; generated table name exceeds 64 chars: "
                    + name);
        }
        return name;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public void migrate() {
        withConnection("schema migration", connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS `" + schemaTable + "` ("
                        + "version INT NOT NULL"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
                statement.execute("CREATE TABLE IF NOT EXISTS `" + entriesTable + "` ("
                        + "domain VARCHAR(64) NOT NULL,"
                        + "repository VARCHAR(64) NOT NULL,"
                        + "entry_id VARCHAR(128) NOT NULL,"
                        + "payload MEDIUMTEXT NOT NULL,"
                        + "updated_at BIGINT NOT NULL,"
                        + "PRIMARY KEY (domain, repository, entry_id)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
            }
            return null;
        });

        withConnection("schema version check", connection -> {
            int version = currentSchemaVersion(connection);
            if (version == 0) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO `" + schemaTable + "`(version) VALUES (?)")) {
                    statement.setInt(1, SCHEMA_VERSION);
                    statement.executeUpdate();
                }
                version = SCHEMA_VERSION;
            }
            if (version != SCHEMA_VERSION) {
                throw new DataException("unsupported data schema version: " + version
                        + " (expected " + SCHEMA_VERSION + ")");
            }
            return null;
        });
    }

    private int currentSchemaVersion(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT version FROM `" + schemaTable + "` ORDER BY version DESC LIMIT 1")) {
            return result.next() ? result.getInt(1) : 0;
        }
    }

    @Override
    public Optional<String> readEntry(DataDomain domain, String repository, String entryId) {
        String sql = "SELECT payload FROM `" + entriesTable + "` "
                + "WHERE domain = ? AND repository = ? AND entry_id = ?";
        return withConnection("read", connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, domain.namespace());
                statement.setString(2, repository);
                statement.setString(3, entryId);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? Optional.of(result.getString(1)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public List<SimpleDataService.Row> readRepository(DataDomain domain, String repository) {
        String sql = "SELECT entry_id, payload FROM `" + entriesTable + "` "
                + "WHERE domain = ? AND repository = ? ORDER BY entry_id";
        return withConnection("read", connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, domain.namespace());
                statement.setString(2, repository);
                List<SimpleDataService.Row> rows = new ArrayList<>();
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        rows.add(new SimpleDataService.Row(result.getString(1), result.getString(2)));
                    }
                }
                return rows;
            }
        });
    }

    private String upsertSql() {
        return "INSERT INTO `" + entriesTable + "`"
                + "(domain, repository, entry_id, payload, updated_at) "
                + "VALUES (?, ?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE payload = VALUES(payload), "
                + "updated_at = VALUES(updated_at)";
    }

    private String deleteSql() {
        return "DELETE FROM `" + entriesTable + "` "
                + "WHERE domain = ? AND repository = ? AND entry_id = ?";
    }

    @Override
    public void writeEntry(DataDomain domain, String repository, String entryId, String payload) {
        execute(upsertSql(), domain.namespace(), repository, entryId, payload, System.currentTimeMillis());
    }

    @Override
    public void deleteEntry(DataDomain domain, String repository, String entryId) {
        execute(deleteSql(), domain.namespace(), repository, entryId);
    }

    /**
     * 多条写/删在同一 InnoDB 事务内提交，并按连续同类型操作分组走
     * {@code addBatch/executeBatch}（JDBC URL 已开启 rewriteBatchedStatements，
     * 驱动会把连续 INSERT 合并成多行语句）。这样 2000 条导入不再触发
     * 2000 次 auto-commit fsync；顺序上与逐条执行一致：同 key 先写后删或
     * 先删后写都按 operations 列表顺序落到同一个事务里。
     *
     * <p>事务失败时整批回滚并丢弃当前连接，避免把 autoCommit=false 或
     * 半提交状态的连接还回池里。</p>
     */
    @Override
    public void writeBatch(List<DataStorage.WriteOperation> operations) {
        if (operations.isEmpty()) {
            return;
        }
        Connection connection = pool.borrow();
        boolean committed = false;
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement upsert = connection.prepareStatement(upsertSql());
                 PreparedStatement delete = connection.prepareStatement(deleteSql())) {
                Boolean pendingDelete = null;
                long now = System.currentTimeMillis();
                for (DataStorage.WriteOperation operation : operations) {
                    boolean isDelete = operation.delete();
                    if (pendingDelete != null && pendingDelete != isDelete) {
                        flushStatementBatch(pendingDelete ? delete : upsert);
                    }
                    if (isDelete) {
                        delete.setString(1, operation.domain().namespace());
                        delete.setString(2, operation.repository());
                        delete.setString(3, operation.entryId());
                        delete.addBatch();
                    } else {
                        upsert.setString(1, operation.domain().namespace());
                        upsert.setString(2, operation.repository());
                        upsert.setString(3, operation.entryId());
                        upsert.setString(4, operation.payload());
                        upsert.setLong(5, now);
                        upsert.addBatch();
                    }
                    pendingDelete = isDelete;
                }
                if (pendingDelete != null) {
                    flushStatementBatch(pendingDelete ? delete : upsert);
                }
            }
            connection.commit();
            committed = true;
        } catch (SQLException error) {
            try {
                connection.rollback();
            } catch (SQLException rollbackError) {
                error.addSuppressed(rollbackError);
            }
            throw new DataException("MySQL batch write failed", error);
        } finally {
            if (committed) {
                try {
                    connection.setAutoCommit(true);
                    pool.release(connection);
                } catch (SQLException resetError) {
                    // 已提交但无法恢复 autoCommit：丢弃连接，下次 borrow 重建。
                    pool.invalidate(connection);
                }
            } else {
                pool.invalidate(connection);
            }
        }
    }

    private static void flushStatementBatch(PreparedStatement statement) throws SQLException {
        statement.executeBatch();
        statement.clearBatch();
    }

    private void execute(String sql, Object... arguments) {
        withConnection("write", connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < arguments.length; index++) {
                    statement.setObject(index + 1, arguments[index]);
                }
                statement.executeUpdate();
            }
            return null;
        });
    }

    /**
     * 借出连接后必须归还到池里，不能直接 {@code close()} 物理连接；这是
     * 连接池与 try-with-resources 最容易踩的反模式。
     */
    private <T> T withConnection(String action, SqlWork<T> work) {
        Connection connection = pool.borrow();
        try {
            return work.run(connection);
        } catch (SQLException error) {
            throw new DataException("MySQL " + action + " failed", error);
        } finally {
            pool.release(connection);
        }
    }

    @Override
    public void close() {
        pool.close();
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection connection) throws SQLException;
    }

    /**
     * 配置快照。校验只接受可安全拼进 DDL/URL 的标识符；密码不进入日志。
     */
    record MySqlSettings(String host, int port, String database, String username,
                         String password, int poolSize, String tablePrefix,
                         long connectTimeoutMillis, long socketTimeoutMillis,
                         boolean useSsl, boolean createDatabase) {

        static MySqlSettings from(ConfigFile config) {
            String host = config.getString("mysql.host", "127.0.0.1").trim();
            if (host.isEmpty() || host.matches(".*[\\s/?#].*")) {
                throw new DataException("mysql.host is empty or contains an invalid character: " + host);
            }
            int port = config.getInt("mysql.port", 3306);
            if (port < 1 || port > 65535) {
                throw new DataException("mysql.port must be 1..65535, got " + port);
            }
            String database = config.getString("mysql.database", "octant").trim();
            if (!database.matches("[A-Za-z0-9_]{1,64}")) {
                throw new DataException("mysql.database must match [A-Za-z0-9_]{1,64}: " + database);
            }
            String username = config.getString("mysql.username", "root").trim();
            if (username.isEmpty()) {
                throw new DataException("mysql.username must not be empty");
            }
            String password = config.getString("mysql.password", "");
            int poolSize = config.getInt("mysql.pool-size", 4);
            if (poolSize < 1 || poolSize > 32) {
                throw new DataException("mysql.pool-size must be 1..32, got " + poolSize);
            }
            String tablePrefix = config.getString("mysql.table-prefix", "octant_").trim();
            if (!tablePrefix.matches("[A-Za-z0-9_]{0,32}")) {
                throw new DataException("mysql.table-prefix must match [A-Za-z0-9_]{0,32}: " + tablePrefix);
            }
            long connectTimeout = clampDuration(
                    config.getDuration("mysql.connect-timeout", Duration.ofSeconds(5)), 1000, 60000);
            long socketTimeout = clampDuration(
                    config.getDuration("mysql.socket-timeout", Duration.ofSeconds(30)), 1000, 300000);
            boolean useSsl = config.getBoolean("mysql.use-ssl", false);
            boolean createDatabase = config.getBoolean("mysql.create-database", true);
            return new MySqlSettings(host, port, database, username, password, poolSize,
                    tablePrefix, connectTimeout, socketTimeout, useSsl, createDatabase);
        }

        private static long clampDuration(Duration duration, long min, long max) {
            long millis = duration.toMillis();
            return Math.max(min, Math.min(max, millis));
        }
    }
}
