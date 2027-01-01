package cc.wecraft.octant.cli;

import cc.wecraft.octant.internal.action.RequireCondition;
import cc.wecraft.octant.internal.script.ScriptSettings;

import java.nio.file.Path;

/**
 * 供 {@code octant-bench} 复用 {@code octant-lint} 包内纯 JVM 实现的桥接入口。
 *
 * <p>只暴露基准需要的两个只读能力：离线配置加载（与 lint 同一份 {@link ConfigLint}
 * 实现）与离线脚本条件校验钩子（与 lint 同一份 {@link OfflineScriptCondition}），
 * 不复制规则、不引入 Bukkit。</p>
 */
public final class CliBenchSupport {

    private CliBenchSupport() {
    }

    /** 一次离线配置加载的摘要。 */
    public record ConfigLoadSnapshot(int filesScanned, int issues, int presetsDeclared) {
    }

    /**
     * 调用 lint 同源的配置加载路径：解析 {@code octant.yml} 与
     * {@code modules/{action,script,animation}.yml} 并汇总问题。
     */
    public static ConfigLoadSnapshot loadConfigs(Path root, String displayRoot) {
        ConfigLint.Result result = ConfigLint.load(root, displayRoot);
        LoadedConfigs configs = result.configs();
        return new ConfigLoadSnapshot(
                result.filesScanned(),
                configs.issues().size(),
                configs.animationSettings().presets().size());
    }

    /**
     * 构造与 lint 同源的脚本条件校验钩子（{@link OfflineScriptCondition}），
     * 让基准里的 23 阶段编译覆盖 ACT014–ACT016 所需的脚本编译链且不触碰 Bukkit。
     */
    public static RequireCondition offlineScriptCondition(ScriptSettings settings) {
        return new OfflineScriptCondition(settings);
    }
}
