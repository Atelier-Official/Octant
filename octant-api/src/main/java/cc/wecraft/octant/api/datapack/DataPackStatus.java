package cc.wecraft.octant.api.datapack;

/**
 * 数据包在 Octant 安装管线中的状态。
 *
 * <p>状态只描述 Octant 侧的文件与安装情况，不承诺服务端已经加载。
 * 服务端是否真正启用由 {@link DataPackHandle#enabled()} 查询。</p>
 */
public enum DataPackStatus {

    /** 已生成到 Octant 暂存目录，尚未复制到世界 datapacks。 */
    STAGED,

    /** 已复制到世界 datapacks，等待服务端重启后加载。 */
    RESTART_REQUIRED,

    /** 已被当前服务端识别并启用（重启加载或运行期 reload 成功）。 */
    ENABLED,

    /** 已安装但当前未启用。 */
    DISABLED,

    /** 生成、校验或复制失败。 */
    FAILED
}
