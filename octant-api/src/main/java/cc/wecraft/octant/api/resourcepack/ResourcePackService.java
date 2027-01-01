package cc.wecraft.octant.api.resourcepack;

import java.util.List;
import java.util.Optional;

/**
 * 资源包构建、归档与查询服务。
 *
 * <p>本服务只负责把内存资源包写成服务器可托管的 ZIP，并返回路径、SHA-1 与
 * 字节数；不替下游决定资源包 URL、不强制玩家下载、不修改 {@code server.properties}。
 * 这些策略属于业务插件或服主。输出文件默认放在
 * {@code plugins/Octant/resourcepacks/<id>.zip}。</p>
 */
public interface ResourcePackService {

    /**
     * 构建并覆盖写出一个资源包 ZIP；失败通过返回句柄的状态表达。
     */
    ResourcePackHandle build(ResourcePack pack);

    /** 按 ID 查询已构建的 ZIP；不存在返回空。 */
    Optional<ResourcePackHandle> find(String id);

    /** 列出当前输出目录中的资源包 ZIP。 */
    List<ResourcePackHandle> packs();

    /** 删除一个已构建的资源包 ZIP。 */
    boolean delete(String id);

    /** 资源包 ZIP 输出目录。 */
    java.nio.file.Path directory();
}
