package cc.wecraft.octant.cli;

import cc.wecraft.octant.internal.action.ActionLimits;
import cc.wecraft.octant.internal.animation.AnimationSettings;
import cc.wecraft.octant.internal.script.ScriptSettings;

import java.util.List;
import java.util.Map;

/**
 * 离线加载后的有效配置（非法字段已回退默认值，同时保留诊断）。
 *
 * @param actionLimits      action.yml 限额
 * @param scriptSettings    script.yml 限额与变量白名单
 * @param animationSettings animation.yml 限额、冲突策略与自定义预设
 * @param modules           octant.yml 中声明的模块开关（未声明时为空）
 * @param presetSourceKeys  自定义预设规范 ID → 配置原始键
 * @param issues            配置校验诊断
 * @param filesScanned      成功/尝试读取的配置与内容文件数由上层汇总
 */
public record LoadedConfigs(
        ActionLimits actionLimits,
        ScriptSettings scriptSettings,
        AnimationSettings animationSettings,
        Map<String, Boolean> modules,
        Map<String, String> presetSourceKeys,
        List<LintIssue> issues
) {

    public LoadedConfigs {
        modules = modules == null ? Map.of() : Map.copyOf(modules);
        presetSourceKeys = presetSourceKeys == null ? Map.of() : Map.copyOf(presetSourceKeys);
        issues = issues == null ? List.of() : List.copyOf(issues);
    }

    public static LoadedConfigs defaults() {
        return new LoadedConfigs(
                ActionLimits.defaults(),
                ScriptSettings.defaults(),
                AnimationSettings.defaults(),
                Map.of(),
                Map.of(),
                List.of());
    }
}
