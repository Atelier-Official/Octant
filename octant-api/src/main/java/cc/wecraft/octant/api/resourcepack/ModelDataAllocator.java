package cc.wecraft.octant.api.resourcepack;

import java.util.Map;
import java.util.OptionalInt;

/**
 * {@code custom_model_data} 模型编号分配器。
 *
 * <p>1.21.4+ 的主路径是 {@code minecraft:item_model} 组件，不再需要数字编号；
 * 但旧资源包、第三方模型库和部分家具插件仍使用 {@code custom_model_data}。
 * 本分配器为这些来源提供稳定、持久化、不会重复的整数编号。</p>
 *
 * <p>键为 {@code namespace:key}，一旦分配就写入数据文件；释放后再次分配可能
 * 复用最小空闲编号，因此下游不应把“释放”当成长期稳定语义。分配范围由
 * {@code modules/resourcepack.yml} 的 {@code model-data.min/max} 控制。</p>
 */
public interface ModelDataAllocator {

    /** 使用配置范围分配；已有编号时原样返回。 */
    int allocate(String namespace, String key);

    /** 使用显式范围分配；已有编号时原样返回，不受新范围影响。 */
    int allocate(String namespace, String key, int min, int max);

    /** 查询已有编号。 */
    OptionalInt find(String namespace, String key);

    /** 释放编号；不存在返回 {@code false}。 */
    boolean release(String namespace, String key);

    /** 当前全部分配，key 为 {@code namespace:key}。 */
    Map<String, Integer> allocations();
}
