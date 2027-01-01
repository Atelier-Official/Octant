package cc.wecraft.octant.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一个已加载配置文件的只读视图。
 *
 * <p>读取方法不缓存二次结果，调用方拿到的是一份不可变快照；热重载后旧引用
 * 仍然可读，但不会看到新值，避免重载过程中出现半新半旧的状态。</p>
 */
public interface ConfigFile {

    /** 相对配置根目录、去掉扩展名的名称，例如 {@code octant}、{@code modules/config}。 */
    String name();

    Path path();

    /** 文件头部的 schema-version；缺失返回 0。 */
    int schemaVersion();

    /** 模块名；缺失返回 null。 */
    String module();

    boolean has(String key);

    /** 缺失返回 null。 */
    String getString(String key);

    String getString(String key, String fallback);

    /** 缺失或类型错误都返回 fallback。 */
    int getInt(String key, int fallback);

    long getLong(String key, long fallback);

    double getDouble(String key, double fallback);

    boolean getBoolean(String key, boolean fallback);

    /**
     * 解析带单位时间，支持 {@code ms/s/m/h/t/d}；无单位直接报错。
     * 缺失时返回 fallback。
     */
    Duration getDuration(String key, Duration fallback);

    /** 缺失返回空列表，不返回 null。 */
    List<String> getStringList(String key);

    /**
     * 把子段读成不可变映射，嵌套的 section 与列表会递归转成 Map/List 纯值。
     *
     * <p>缺失或不是映射时返回空 Map；配方、菜单这类结构化配置用它，
     * 不需要为了拿一个子段就暴露底层 YAML 对象。</p>
     */
    default Map<String, Object> getSection(String key) {
        return Map.of();
    }

    /**
     * 读取映射列表，常见于 {@code ingredients: [- item: ..., amount: 1]}。
     *
     * <p>缺失返回空列表；列表项不是映射时由实现报类型错误。</p>
     */
    default List<Map<String, Object>> getMapList(String key) {
        return List.of();
    }

    /** 当前文件的顶层键集合，用于诊断未知键。 */
    Set<String> keys();
}
