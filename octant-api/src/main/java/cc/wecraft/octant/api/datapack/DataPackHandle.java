package cc.wecraft.octant.api.datapack;

import java.nio.file.Path;

/**
 * 一个已安装或待安装数据包的只读句柄。
 *
 * <p>句柄只暴露路径和状态，不把内部文件树直接交给下游修改。需要修改时
 * 应重新 build/install，避免运行期出现半新半旧的文件。</p>
 */
public interface DataPackHandle {

    /** 数据包 ID。 */
    String id();

    /** Octant 暂存目录中的根路径。 */
    Path stagedPath();

    /** 世界 datapacks 中的根路径；未安装时为 {@code null}。 */
    Path installedPath();

    /** 当前安装状态。 */
    DataPackStatus status();

    /** 服务端是否已识别并启用该包；未加载时为 {@code false}。 */
    boolean enabled();

    /** 状态说明或失败原因；成功时可为空字符串。 */
    String message();
}
