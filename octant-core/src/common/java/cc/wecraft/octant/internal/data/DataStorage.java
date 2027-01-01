package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.DataDomain;

import java.util.List;
import java.util.Optional;

/**
 * 数据模块的底层存储方言。
 *
 * <p>上层 {@link SimpleDataService} 只负责缓存、写队列和公开 API；连接、
 * 建表、查询与 UPSERT 都落在具体实现里。SQLite 保持单连接，MySQL 使用
 * 固定大小连接池。换存储不改变仓库契约，也不改变 {@code flush()} 的
 * 耐久边界。</p>
 */
interface DataStorage extends AutoCloseable {

    /** 启动日志和诊断用；不得包含密码。 */
    String description();

    /** 建表并校验 schema 版本；失败抛 {@code DataException}。 */
    void migrate();

    Optional<String> readEntry(DataDomain domain, String repository, String entryId);

    List<SimpleDataService.Row> readRepository(DataDomain domain, String repository);

    void writeEntry(DataDomain domain, String repository, String entryId, String payload);

    void deleteEntry(DataDomain domain, String repository, String entryId);

    /**
     * 批量落盘：按列表顺序执行写/删，由存储实现保证同一批在单个事务内
     * 提交或回滚。默认实现逐条执行，方便测试替身；SQLite 与 MySQL 覆盖为
     * 真正的批量事务，避免 MySQL 每条记录一次 auto-commit 的 fsync 开销。
     */
    default void writeBatch(List<WriteOperation> operations) {
        for (WriteOperation operation : operations) {
            if (operation.delete()) {
                deleteEntry(operation.domain(), operation.repository(), operation.entryId());
            } else {
                writeEntry(operation.domain(), operation.repository(), operation.entryId(),
                        operation.payload());
            }
        }
    }

    /** 一条写/删操作；删除时 payload 为 null。 */
    record WriteOperation(boolean delete, DataDomain domain, String repository,
                          String entryId, String payload) {

        static WriteOperation put(DataDomain domain, String repository, String entryId, String payload) {
            return new WriteOperation(false, domain, repository, entryId, payload);
        }

        static WriteOperation remove(DataDomain domain, String repository, String entryId) {
            return new WriteOperation(true, domain, repository, entryId, null);
        }
    }

    @Override
    void close();
}
