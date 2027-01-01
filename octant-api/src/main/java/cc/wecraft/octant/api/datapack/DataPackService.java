package cc.wecraft.octant.api.datapack;

import java.util.List;
import java.util.Optional;

/**
 * 数据包生成、安装与状态查询服务。
 *
 * <p>默认以“暂存 + 复制到世界 datapacks + 重启生效”为主；配置
 * {@code apply-mode: reload} 时，{@link #apply(DataPackHandle)} 会在服务端主线程
 * 尝试 {@code refreshPacks + setEnabled + reloadData}。运行时刷新是全局操作，
 * 失败会返回 {@link DataPackStatus#RESTART_REQUIRED}，不会静默报告成功。所有失败
 * 通过句柄状态和 {@link DataPackApplyResult} 返回，不向业务层抛安装异常。</p>
 */
public interface DataPackService {

    /**
     * 校验器；安装前与落盘后都会使用同一份规则。
     */
    DataPackValidator validator();

    /**
     * 安装一个内存数据包产物到 Octant 暂存目录。
     */
    DataPackHandle install(DataPack pack);

    /**
     * 安装一个外部来源到 Octant 暂存目录。
     */
    DataPackHandle install(DataPackSource source);

    /**
     * 按 ID 查询已暂存/已安装的包。
     */
    Optional<DataPackHandle> find(String id);

    /**
     * 列出 Octant 管理的数据包。
     */
    List<DataPackHandle> packs();

    /**
     * 把暂存包复制到世界 datapacks。
     *
     * <p>默认返回 {@link DataPackStatus#RESTART_REQUIRED}，等待重启；配置
     * {@code apply-mode: reload} 且从服务端主线程调用时，会尝试运行期刷新并
     * 返回 {@link DataPackStatus#ENABLED}。运行期刷新失败仍返回
     * {@code RESTART_REQUIRED}。</p>
     */
    DataPackApplyResult apply(DataPackHandle handle);

    /**
     * 删除 Octant 暂存目录与世界 datapacks 中由该 ID 管理的包。
     */
    boolean uninstall(String id);
}
