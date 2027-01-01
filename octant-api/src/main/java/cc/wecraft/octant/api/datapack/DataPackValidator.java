package cc.wecraft.octant.api.datapack;

import java.nio.file.Path;

/**
 * 数据包校验器。
 *
 * <p>校验分为内存产物与已落盘目录两种入口：Builder 产物可在安装前直接检查，
 * 外部目录/classpath 来源则在写入暂存目录后检查。校验器只报告问题，不修改文件。</p>
 */
public interface DataPackValidator {

    /**
     * 校验内存中的 {@link DataPack}。
     */
    ValidationReport validate(DataPack pack);

    /**
     * 校验已落盘的数据包目录；目录根部必须包含 {@code pack.mcmeta}。
     *
     * <p>IO 错误会转成 {@link ValidationSeverity#ERROR} 报告，不向调用方抛出。</p>
     */
    ValidationReport validate(Path packDirectory);
}
