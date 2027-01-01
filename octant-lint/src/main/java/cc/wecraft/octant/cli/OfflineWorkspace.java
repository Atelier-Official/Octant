package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 离线工作区：把配置、时间线、配方、资源包与技能一次性加载并校验，lint 与 simulate
 * 共用同一份结果，保证模拟器只运行离线校验通过的技能。
 */
public final class OfflineWorkspace {

    private OfflineWorkspace() {
    }

    /**
     * @param displayRoot    报告展示用的 root 文本
     * @param report         lint 报告
     * @param configs        已加载的有效配置
     * @param animations     编译通过的时间线（规范 ID → 定义）
     * @param outcomes       所有技能出现（含编译失败者）
     * @param compiledSkills 编译通过的技能（ID → ActionLine）
     */
    public record Analysis(
            String displayRoot,
            LintReport report,
            LoadedConfigs configs,
            Map<String, AnimationDefinition> animations,
            List<ActionLint.SkillOutcome> outcomes,
            Map<String, ActionLine> compiledSkills
    ) {
    }

    public static Analysis analyze(Path root, String displayRoot) {
        ConfigLint.Result configResult = ConfigLint.load(root, displayRoot);
        LoadedConfigs configs = configResult.configs();
        AnimationLint.Result animationResult = AnimationLint.load(root, configs);
        RecipeLint.Result recipeResult = RecipeLint.load(root);
        AssetLint.Result assetResult = AssetLint.load(root);

        Set<String> knownItems = new LinkedHashSet<>(recipeResult.customItems());
        knownItems.addAll(assetResult.manifestItems());
        Set<String> ownedNamespaces = new LinkedHashSet<>();
        for (String item : knownItems) {
            int colon = item.indexOf(':');
            if (colon > 0) {
                String namespace = item.substring(0, colon).toLowerCase(Locale.ROOT);
                if (!"minecraft".equals(namespace)) {
                    ownedNamespaces.add(namespace);
                }
            }
        }
        ActionLint.CustomItemHints hints = ActionLint.CustomItemHints.of(knownItems, ownedNamespaces);
        ActionLint.Result actionResult = ActionLint.load(root, configs, hints, animationResult.animations());

        List<LintIssue> issues = new ArrayList<>();
        issues.addAll(configs.issues());
        issues.addAll(animationResult.issues());
        issues.addAll(actionResult.issues());
        issues.addAll(recipeResult.issues());
        issues.addAll(assetResult.issues());

        int files = configResult.filesScanned() + animationResult.filesScanned()
                + recipeResult.filesScanned() + assetResult.filesScanned()
                + actionResult.filesScanned();
        if (files == 0) {
            issues.add(LintIssue.error("LINT_NO_FILES", "", "", 0,
                    "未找到可校验文件（octant.yml / modules/action.yml / modules/script.yml / "
                            + "modules/animation.yml / modules/resourcepack.yml / action/skills/*.yml / "
                            + "animations/*.yml / recipes/*.yml / resourcepack/manifest.yml）",
                    "确认 --root 指向服务端的 plugins/Octant 数据目录"));
        }
        int presetCount = new SimpleParticlePresetService(
                configs.animationSettings().limits(),
                configs.animationSettings().presets()).ids().size();
        LintReport report = new LintReport(
                displayRoot,
                files,
                actionResult.outcomes().size(),
                animationResult.animations().size(),
                presetCount,
                recipeResult.recipesLoaded(),
                assetResult.assetsLoaded(),
                issues);
        return new Analysis(
                displayRoot,
                report,
                configs,
                animationResult.animations(),
                actionResult.outcomes(),
                actionResult.compiledSkills());
    }
}
