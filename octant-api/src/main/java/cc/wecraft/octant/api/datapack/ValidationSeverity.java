package cc.wecraft.octant.api.datapack;

/**
 * 校验问题级别。
 *
 * <p>当前只有错误和警告两级：错误会阻止安装，警告只进入诊断。</p>
 */
public enum ValidationSeverity {
    ERROR,
    WARNING
}
