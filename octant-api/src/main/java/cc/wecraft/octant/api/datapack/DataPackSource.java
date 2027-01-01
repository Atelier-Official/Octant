package cc.wecraft.octant.api.datapack;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 数据包来源。
 *
 * <p>来源可以是内存中的 {@link DataPack}、外部目录，或插件 jar 内的资源目录。
 * 实现必须把内容写到给定目录，不得写到目录之外。</p>
 */
public interface DataPackSource {

    /** 数据包 ID；用于暂存目录与世界 datapacks 目录命名。 */
    String id();

    /**
     * 把完整数据包写入目标目录。
     *
     * <p>目标目录由调用方创建；实现可以覆盖已存在文件，但不得删除目标目录之外
     * 的任何内容。</p>
     */
    void writeTo(Path directory) throws IOException;
}
