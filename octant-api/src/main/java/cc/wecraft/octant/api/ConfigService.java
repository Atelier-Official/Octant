package cc.wecraft.octant.api;

import java.nio.file.Path;

/**
 * 配置服务。
 *
 * <p>只负责把 Octant 自己的配置文件加载成 {@link ConfigFile} 快照；不替下游
 * 插件读配置，也不执行配置里的代码。所有路径都相对 Octant 数据目录。</p>
 */
public interface ConfigService {

    /**
     * 加载文件；相对路径会自动补 {@code .yml}，绝对路径按原样读取。
     * 同一名称重复加载会替换旧快照。
     */
    ConfigFile load(String relativePath);

    ConfigFile load(Path path);

    /** 取已加载快照；未加载返回 null。名称不含扩展名。 */
    ConfigFile get(String name);

    boolean isLoaded(String name);

    /** 重新加载全部已加载文件；失败时保留上一份快照。 */
    void reload();

    /**
     * 把 jar 内默认资源释放到配置目录；目标已存在时不覆盖。
     */
    void saveDefault(String resourcePath, String targetName);
}
