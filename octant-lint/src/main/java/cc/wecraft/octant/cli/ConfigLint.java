package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticleShape;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.internal.action.ActionLimits;
import cc.wecraft.octant.internal.action.ActionTriggerTypes;
import cc.wecraft.octant.internal.animation.AnimationConflictPolicy;
import cc.wecraft.octant.internal.animation.AnimationSettings;
import cc.wecraft.octant.internal.animation.ParticlePresetDefaults;
import cc.wecraft.octant.internal.script.ScriptSettings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 校验 octant.yml 与 modules/{action,script,animation}.yml。
 *
 * <p>这些配置在运行时由各模块严格解析；离线侧用同一套上下限与默认值做逐字段检查，
 * 并给出精确的键路径与行号。非法字段回退到默认值继续检查后续文件，避免一处错误
 * 掩盖整份配置。</p>
 */
final class ConfigLint {

    static final Set<String> MODULES = Set.of(
            "kernel", "config", "data", "text", "action", "ui", "item", "datapack",
            "resourcepack", "stat", "craft", "economy", "tx", "work", "display", "script", "animation");

    private static final Pattern VARIABLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> RESERVED_NAMES = Set.of("true", "false", "and", "or", "not");
    private static final int MAX_WHITELIST = 128;

    private ConfigLint() {
    }

    record Result(LoadedConfigs configs, int filesScanned) {
    }

    static Result load(Path root, String displayRoot) {
        List<LintIssue> issues = new ArrayList<>();
        int files = 0;
        Map<String, Boolean> modules = Map.of();

        Path octantFile = root.resolve("octant.yml");
        if (Files.isRegularFile(octantFile)) {
            files++;
            modules = lintOctant(octantFile, "octant.yml", issues);
        }

        ActionLimits actionLimits;
        Path actionFile = root.resolve("modules").resolve("action.yml");
        if (Files.isRegularFile(actionFile)) {
            files++;
            actionLimits = lintAction(actionFile, "modules/action.yml", issues);
        } else {
            actionLimits = ActionLimits.defaults();
        }

        ScriptSettings scriptSettings;
        Path scriptFile = root.resolve("modules").resolve("script.yml");
        if (Files.isRegularFile(scriptFile)) {
            files++;
            scriptSettings = lintScript(scriptFile, "modules/script.yml", issues);
        } else {
            scriptSettings = ScriptSettings.defaults();
        }

        AnimationLoad animationLoad;
        Path animationFile = root.resolve("modules").resolve("animation.yml");
        if (Files.isRegularFile(animationFile)) {
            files++;
            animationLoad = lintAnimation(animationFile, "modules/animation.yml", issues);
        } else {
            animationLoad = new AnimationLoad(AnimationSettings.defaults(), Map.of());
        }

        LoadedConfigs configs = new LoadedConfigs(
                actionLimits,
                scriptSettings,
                animationLoad.settings(),
                modules,
                animationLoad.presetSourceKeys(),
                List.copyOf(issues));
        return new Result(configs, files);
    }

    private record AnimationLoad(AnimationSettings settings, Map<String, String> presetSourceKeys) {
    }

    // ---------------------------------------------------------------- octant.yml

    private static Map<String, Boolean> lintOctant(Path file, String rel, List<LintIssue> issues) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return Map.of();
        }
        Map<String, Object> root = doc.root();
        header(doc, rel, 1, null, issues, "octant.yml");

        Set<String> allowed = Set.of("schema-version", "modules", "diagnostics");
        for (String key : root.keySet()) {
            if (!allowed.contains(key)) {
                issues.add(LintIssue.warning("LINT_UNKNOWN_KEY", rel, key, doc.lineOf(key),
                        "未知顶层键 `" + key + "`（运行时忽略）",
                        "可删除；已支持顶层键：" + String.join(", ", allowed)));
            }
        }
        Map<String, Boolean> modules = new LinkedHashMap<>();
        Object modulesRaw = root.get("modules");
        if (modulesRaw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, "modules", 1,
                    "缺少 modules 映射", "补充至少一个模块开关，例如 action: true"));
        } else if (!(modulesRaw instanceof Map<?, ?> modulesMap)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, "modules", doc.lineOf("modules"),
                    "modules 必须是映射（模块名: 布尔）"));
        } else {
            for (Map.Entry<?, ?> entry : modulesMap.entrySet()) {
                String name = String.valueOf(entry.getKey());
                String path = "modules." + name;
                if (!MODULES.contains(name)) {
                    issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path),
                            "未知模块名 `" + name + "`",
                            "可用模块：" + String.join(", ", MODULES.stream().sorted().toList())));
                    continue;
                }
                if (!(entry.getValue() instanceof Boolean value)) {
                    issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                            "模块开关必须是 true/false，实际为 " + describe(entry.getValue())));
                    continue;
                }
                modules.put(name, value);
            }
        }
        Object diagnostics = root.get("diagnostics");
        if (diagnostics != null) {
            if (!(diagnostics instanceof Map<?, ?> map)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "diagnostics", doc.lineOf("diagnostics"),
                        "diagnostics 必须是映射"));
            } else {
                Set<String> known = Set.of("command", "log-module-states");
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    String path = "diagnostics." + key;
                    if (!known.contains(key)) {
                        issues.add(LintIssue.warning("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path),
                                "未知 diagnostics 键 `" + key + "`"));
                    } else if (!(entry.getValue() instanceof Boolean)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "必须是 true/false，实际为 " + describe(entry.getValue())));
                    }
                }
            }
        }
        return modules;
    }

    // ---------------------------------------------------------------- action.yml

    private static ActionLimits lintAction(Path file, String rel, List<LintIssue> issues) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return ActionLimits.defaults();
        }
        Map<String, Object> root = doc.root();
        header(doc, rel, 1, "action", issues, null);
        allowOnly(doc, rel, root, "", Set.of("schema-version", "module", "limits", "defaults", "triggers"),
                LintIssue.Severity.ERROR, issues);
        allowOnlySection(doc, rel, root, "limits",
                Set.of("max-stages", "max-depth", "max-targets", "max-loops"), issues);

        ActionLimits defaults = ActionLimits.defaults();
        int maxStages = intField(doc, rel, root, "limits", "limits.max-stages",
                defaults.maxStages(), 1, 512, issues);
        int maxDepth = intField(doc, rel, root, "limits", "limits.max-depth",
                defaults.maxDepth(), 1, 32, issues);
        int maxTargets = intField(doc, rel, root, "limits", "limits.max-targets",
                defaults.maxTargets(), 1, 256, issues);
        int maxLoops = intField(doc, rel, root, "limits", "limits.max-loops",
                defaults.maxLoops(), 1, 200, issues);
        ActionLimits limits = new ActionLimits(maxStages, maxDepth, maxTargets, maxLoops);

        Object defaultsRaw = root.get("defaults");
        if (defaultsRaw != null) {
            if (!(defaultsRaw instanceof Map<?, ?> map)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "defaults", doc.lineOf("defaults"),
                        "defaults 必须是映射"));
            } else {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    String path = "defaults." + key;
                    if (!key.equals("particle-count") && !key.equals("sound-volume")) {
                        issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, path, doc.lineOf(path),
                                "未知 defaults 键 `" + key + "`（当前运行时未读取该键）"));
                    } else if (!(entry.getValue() instanceof Number)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "必须是数字，实际为 " + describe(entry.getValue())));
                    }
                }
            }
        }

        Object triggersRaw = root.get("triggers");
        if (triggersRaw != null) {
            if (!(triggersRaw instanceof Map<?, ?> map)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "triggers", doc.lineOf("triggers"),
                        "triggers 必须是映射"));
            } else {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String rawKey = String.valueOf(entry.getKey());
                    String path = "triggers." + rawKey;
                    String canonical = ActionTriggerTypes.canonical(rawKey);
                    if (!ActionTriggerTypes.BUILTIN.contains(canonical)) {
                        issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path),
                                "未知触发器 `" + rawKey + "`",
                                "内置触发器：" + String.join(", ", ActionTriggerTypes.BUILTIN)));
                    }
                    if (!(entry.getValue() instanceof Boolean)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "触发器开关必须是 true/false，实际为 " + describe(entry.getValue())));
                    }
                }
            }
        }
        return limits;
    }

    // ---------------------------------------------------------------- script.yml

    private static ScriptSettings lintScript(Path file, String rel, List<LintIssue> issues) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return ScriptSettings.defaults();
        }
        Map<String, Object> root = doc.root();
        header(doc, rel, 1, "script", issues, null);
        allowOnly(doc, rel, root, "", Set.of("schema-version", "module", "limits", "variables"),
                LintIssue.Severity.ERROR, issues);
        allowOnlySection(doc, rel, root, "limits",
                Set.of("max-length", "max-steps", "max-depth", "timeout-ms", "cache-size"), issues);

        ExpressionLimits defaults = ExpressionLimits.defaults();
        int maxLength = intField(doc, rel, root, "limits", "limits.max-length",
                defaults.maxLength(), 16, 4096, issues);
        int maxSteps = intField(doc, rel, root, "limits", "limits.max-steps",
                defaults.maxSteps(), 1, 10000, issues);
        int maxDepth = intField(doc, rel, root, "limits", "limits.max-depth",
                defaults.maxDepth(), 1, 64, issues);
        int timeout = intField(doc, rel, root, "limits", "limits.timeout-ms",
                defaults.timeoutMillis(), 1, 1000, issues);
        int cacheSize = intField(doc, rel, root, "limits", "limits.cache-size",
                defaults.cacheSize(), 0, 4096, issues);

        List<String> whitelist = new ArrayList<>(ScriptSettings.DEFAULT_WHITELIST);
        boolean whitelistDeclared = false;
        Object variablesRaw = root.get("variables");
        if (variablesRaw != null) {
            if (!(variablesRaw instanceof Map<?, ?> variablesMap)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "variables", doc.lineOf("variables"),
                        "variables 必须是映射"));
            } else {
                for (Map.Entry<?, ?> entry : variablesMap.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    String path = "variables." + key;
                    if (!key.equals("whitelist")) {
                        issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path),
                                "未知 variables 键 `" + key + "`", "仅支持 variables.whitelist"));
                        continue;
                    }
                    Object listRaw = entry.getValue();
                    if (!(listRaw instanceof List<?> list)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "variables.whitelist 必须是字符串列表"));
                        continue;
                    }
                    List<String> parsed = new ArrayList<>();
                    Map<String, Integer> firstIndex = new LinkedHashMap<>();
                    int index = 0;
                    for (Object item : list) {
                        String itemPath = path + "[" + index + "]";
                        int line = doc.lineOf(itemPath);
                        index++;
                        if (!(item instanceof String rawName)) {
                            issues.add(LintIssue.error("LINT_TYPE", rel, itemPath, line,
                                    "变量名必须是字符串，实际为 " + describe(item)));
                            continue;
                        }
                        String name = rawName.trim();
                        if (name.isEmpty()) {
                            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, itemPath, line,
                                    "变量名不能为空"));
                            continue;
                        }
                        if (!VARIABLE_NAME.matcher(name).matches()) {
                            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, itemPath, line,
                                    "变量名 `" + name + "` 非法（只允许字母/数字/下划线，且不能以数字开头）"));
                            continue;
                        }
                        if (RESERVED_NAMES.contains(name)) {
                            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, itemPath, line,
                                    "变量名 `" + name + "` 是表达式保留字"));
                            continue;
                        }
                        Integer previous = firstIndex.putIfAbsent(name, index);
                        if (previous != null) {
                            issues.add(LintIssue.warning("LINT_DUPLICATE_ID", rel, itemPath, line,
                                    "白名单变量 `" + name + "` 重复（首次出现在第 " + previous + " 项，运行时去重）"));
                            continue;
                        }
                        parsed.add(name);
                    }
                    if (parsed.size() > MAX_WHITELIST) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "变量白名单最多 " + MAX_WHITELIST + " 个，实际 " + parsed.size()));
                        parsed = new ArrayList<>(parsed.subList(0, MAX_WHITELIST));
                    }
                    whitelist = parsed;
                    whitelistDeclared = true;
                }
            }
        }
        if (!whitelistDeclared) {
            whitelist = ScriptSettings.DEFAULT_WHITELIST;
        }
        return new ScriptSettings(new ExpressionLimits(maxLength, maxSteps, maxDepth, timeout, cacheSize), whitelist);
    }

    // ---------------------------------------------------------------- animation.yml

    private static AnimationLoad lintAnimation(Path file, String rel, List<LintIssue> issues) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return new AnimationLoad(AnimationSettings.defaults(), Map.of());
        }
        Map<String, Object> root = doc.root();
        header(doc, rel, 1, "animation", issues, null);
        allowOnly(doc, rel, root, "",
                Set.of("schema-version", "module", "limits", "conflict-policy", "presets"),
                LintIssue.Severity.ERROR, issues);
        allowOnlySection(doc, rel, root, "limits",
                Set.of("max-tracks", "max-keyframes", "max-duration-ticks", "max-active", "max-particles"), issues);

        AnimationLimits defaults = AnimationLimits.defaults();
        int maxTracks = intField(doc, rel, root, "limits", "limits.max-tracks",
                defaults.maxTracks(), 1, 64, issues);
        int maxKeyframes = intField(doc, rel, root, "limits", "limits.max-keyframes",
                defaults.maxKeyframesPerTrack(), 1, 512, issues);
        long maxDuration = longField(doc, rel, root, "limits", "limits.max-duration-ticks",
                defaults.maxDurationTicks(), 1L, 72000L, issues);
        int maxActive = intField(doc, rel, root, "limits", "limits.max-active",
                defaults.maxActivePlaybacks(), 1, 2048, issues);
        int maxParticles = intField(doc, rel, root, "limits", "limits.max-particles",
                defaults.maxParticlesPerPlay(), 1, 4096, issues);
        AnimationLimits limits;
        try {
            limits = new AnimationLimits(maxTracks, maxKeyframes, maxDuration, maxActive, maxParticles);
        } catch (IllegalArgumentException error) {
            limits = defaults;
        }

        AnimationConflictPolicy policy = AnimationConflictPolicy.REPLACE;
        Object policyRaw = root.get("conflict-policy");
        if (policyRaw != null) {
            if (!(policyRaw instanceof String text)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "conflict-policy", doc.lineOf("conflict-policy"),
                        "conflict-policy 必须是字符串（replace/ignore），实际为 " + describe(policyRaw)));
            } else {
                try {
                    policy = AnimationConflictPolicy.parse(text);
                } catch (IllegalArgumentException error) {
                    issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, "conflict-policy",
                            doc.lineOf("conflict-policy"), error.getMessage(),
                            "可用值：replace / ignore"));
                }
            }
        }

        List<ParticlePreset> presets = new ArrayList<>();
        Map<String, String> sourceKeys = new LinkedHashMap<>();
        Object presetsRaw = root.get("presets");
        if (presetsRaw != null) {
            if (!(presetsRaw instanceof Map<?, ?> presetsMap)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "presets", doc.lineOf("presets"),
                        "presets 必须是映射（预设 ID: 定义）"));
            } else {
                lintPresets(doc, rel, presetsMap, limits, presets, sourceKeys, issues);
            }
        }
        AnimationSettings settings = new AnimationSettings(limits, policy, presets);
        return new AnimationLoad(settings, sourceKeys);
    }

    private static void lintPresets(YamlDocument doc, String rel, Map<?, ?> presetsMap, AnimationLimits limits,
                                    List<ParticlePreset> presets, Map<String, String> sourceKeys,
                                    List<LintIssue> issues) {
        Map<String, String> firstRawKey = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : presetsMap.entrySet()) {
            String rawId = String.valueOf(entry.getKey());
            String path = "presets." + rawId;
            String id = AnimationSettings.canonicalPresetId(rawId);
            if (!ParticlePreset.isValidId(id)) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                        "预设 ID 非法：" + rawId, "格式 <namespace>:<path>，或在配置中写短名（自动补 octant:）"));
                continue;
            }
            String previousRaw = firstRawKey.putIfAbsent(id, rawId);
            if (previousRaw != null) {
                issues.add(LintIssue.error("LINT_DUPLICATE_ID", rel, path, doc.lineOf(path),
                        "预设 ID `" + id + "` 重复（`" + previousRaw + "` 与 `" + rawId + "` 归一化为同一 ID）",
                        "保留一个配置键；同一文件名下不同原始键也会归一化冲突"));
                continue;
            }
            if (!(entry.getValue() instanceof Map<?, ?> rawMap)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "预设定义必须是映射（shape/particle/参数）"));
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<?, ?> item : rawMap.entrySet()) {
                map.put(String.valueOf(item.getKey()), item.getValue());
            }
            Object shapeRaw = map.get("shape");
            if (shapeRaw == null) {
                issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, path + ".shape", doc.lineOf(path),
                        "缺少 shape", "可用：point / ring / helix / sphere"));
                continue;
            }
            ParticleShape shape;
            try {
                shape = ParticleShape.parse(String.valueOf(shapeRaw));
            } catch (IllegalArgumentException error) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path + ".shape",
                        doc.lineOf(path + ".shape"), error.getMessage(),
                        "可用：point / ring / helix / sphere"));
                continue;
            }
            Set<String> allowedKeys = new LinkedHashSet<>(List.of("shape", "particle", "count", "radius", "speed"));
            if (shape != ParticleShape.POINT) {
                allowedKeys.add("y-offset");
            }
            if (shape == ParticleShape.HELIX) {
                allowedKeys.add("height");
                allowedKeys.add("turns");
            }
            boolean shapeOk = true;
            for (String key : map.keySet()) {
                if (!allowedKeys.contains(key)) {
                    issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, path + "." + key,
                            doc.lineOf(path + "." + key),
                            "shape=" + shape.key() + " 不支持参数 `" + key + "`",
                            "可用参数：" + String.join(", ", allowedKeys)));
                    shapeOk = false;
                }
            }
            if (!map.containsKey("particle")) {
                issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, path + ".particle", doc.lineOf(path),
                        "缺少 particle"));
                shapeOk = false;
            }
            if (!shapeOk) {
                continue;
            }
            Map<String, Object> values = new LinkedHashMap<>(map);
            values.remove("shape");
            try {
                ParticlePreset preset = ParticlePresetDefaults.build(id, shape, values);
                presets.add(preset);
                sourceKeys.put(id, rawId);
                int count = preset.parameter("count")
                        .map(parameter -> (int) Math.round(ParticlePresetDefaults.parseNumber(
                                "count", parameter.defaultValue())))
                        .orElse(0);
                if (count > limits.maxParticlesPerPlay()) {
                    issues.add(LintIssue.warning("PRESET_LIMIT", rel, path + ".count",
                            doc.lineOf(path + ".count"),
                            "预设 `" + id + "` 的 count=" + count + " 超过 limits.max-particles="
                                    + limits.maxParticlesPerPlay() + "，运行时解析会失败",
                            "降低 count 或提高 limits.max-particles"));
                }
            } catch (IllegalArgumentException error) {
                String detail = error.getMessage() == null ? "" : error.getMessage();
                String keyPath = path;
                if (detail.startsWith("unknown parameter '")) {
                    keyPath = path + ".shape";
                } else if (detail.startsWith("parameter ")) {
                    String name = detail.substring("parameter ".length()).split(" ", 2)[0];
                    keyPath = path + "." + name;
                }
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, keyPath, doc.lineOf(keyPath),
                        "预设配置无效：" + detail));
            }
        }
    }

    // ---------------------------------------------------------------- shared helpers

    private static void header(YamlDocument doc, String rel, int version, String module,
                               List<LintIssue> issues, String special) {
        Map<String, Object> root = doc.root();
        Object schemaVersion = root.get("schema-version");
        if (schemaVersion == null) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "schema-version", 1,
                    "缺少 schema-version", "补充 schema-version: " + version));
        } else if (!(schemaVersion instanceof Number number) || !integerEquals(number, version)) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "schema-version", doc.lineOf("schema-version"),
                    "schema-version 必须为 " + version + "，实际为 " + describe(schemaVersion)));
        }
        if (module != null) {
            Object moduleValue = root.get("module");
            if (moduleValue == null) {
                issues.add(LintIssue.error("LINT_HEADER", rel, "module", 1,
                        "缺少 module 字段", "补充 module: " + module));
            } else if (!module.equals(String.valueOf(moduleValue))) {
                issues.add(LintIssue.error("LINT_HEADER", rel, "module", doc.lineOf("module"),
                        "module 必须为 `" + module + "`，实际为 " + describe(moduleValue)));
            }
        } else if (special != null && !root.containsKey("modules")) {
            // octant.yml 的 modules 由 lintOctant 单独报告
        }
    }

    private static void allowOnly(YamlDocument doc, String rel, Map<String, Object> map, String prefix,
                                  Set<String> allowed, LintIssue.Severity severity, List<LintIssue> issues) {
        for (String key : map.keySet()) {
            if (allowed.contains(key)) {
                continue;
            }
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            String message = "未知键 `" + path + "`（不在允许集合内）";
            String suggestion = "允许的键：" + String.join(", ", allowed);
            issues.add(severity == LintIssue.Severity.ERROR
                    ? LintIssue.error("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path), message, suggestion)
                    : LintIssue.warning("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path), message, suggestion));
        }
    }

    private static int intField(YamlDocument doc, String rel, Map<String, Object> root, String section,
                                String path, int fallback, int min, int max, List<LintIssue> issues) {
        Object parentRaw = root.get(section);
        if (parentRaw == null) {
            return fallback;
        }
        String child = path.contains(".") ? path.substring(path.indexOf('.') + 1) : path;
        if (!(parentRaw instanceof Map<?, ?> parent)) {
            if (issues.stream().noneMatch(issue -> issue.file().equals(rel)
                    && issue.path().equals(section) && issue.code().equals("LINT_TYPE"))) {
                issues.add(LintIssue.error("LINT_TYPE", rel, section, doc.lineOf(section),
                        section + " 必须是映射"));
            }
            return fallback;
        }
        for (Map.Entry<?, ?> entry : parent.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!key.equals(child)) {
                continue;
            }
            Object raw = entry.getValue();
            if (!(raw instanceof Number number) || !isIntegral(number)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        path + " 必须是整数，实际为 " + describe(raw)));
                return fallback;
            }
            long value = number.longValue();
            if (value < min || value > max) {
                issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                        path + " 必须在 " + min + ".." + max + "，实际为 " + value,
                        "使用区间内的值，或删除该项使用默认值 " + fallback));
                return fallback;
            }
            return (int) value;
        }
        return fallback;
    }

    private static long longField(YamlDocument doc, String rel, Map<String, Object> root, String section,
                                  String path, long fallback, long min, long max, List<LintIssue> issues) {
        Object parentRaw = root.get(section);
        if (parentRaw == null) {
            return fallback;
        }
        String child = path.contains(".") ? path.substring(path.indexOf('.') + 1) : path;
        if (!(parentRaw instanceof Map<?, ?> parent)) {
            if (issues.stream().noneMatch(issue -> issue.file().equals(rel)
                    && issue.path().equals(section) && issue.code().equals("LINT_TYPE"))) {
                issues.add(LintIssue.error("LINT_TYPE", rel, section, doc.lineOf(section),
                        section + " 必须是映射"));
            }
            return fallback;
        }
        for (Map.Entry<?, ?> entry : parent.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!key.equals(child)) {
                continue;
            }
            Object raw = entry.getValue();
            if (!(raw instanceof Number number) || !isIntegral(number)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        path + " 必须是整数，实际为 " + describe(raw)));
                return fallback;
            }
            long value = number.longValue();
            if (value < min || value > max) {
                issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                        path + " 必须在 " + min + ".." + max + "，实际为 " + value,
                        "使用区间内的值，或删除该项使用默认值 " + fallback));
                return fallback;
            }
            return value;
        }
        return fallback;
    }

    private static boolean isIntegral(Number number) {
        double value = number.doubleValue();
        return Double.isFinite(value) && value == Math.rint(value);
    }

    private static boolean integerEquals(Number number, long expected) {
        return isIntegral(number) && number.longValue() == expected;
    }

    static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            return "\"" + text + "\"";
        }
        if (value instanceof Map<?, ?>) {
            return "映射";
        }
        if (value instanceof List<?>) {
            return "列表";
        }
        return value.getClass().getSimpleName() + "(" + value + ")";
    }

    /**
     * 校验 limits 下未列出的键（供 action/script/animation 模块配置调用；
     * 未显式列入 allowed 的 limits 子键一律报错）。
     */
    static void allowOnlySection(YamlDocument doc, String rel, Map<String, Object> root, String section,
                                 Set<String> allowed, List<LintIssue> issues) {
        Object sectionRaw = root.get(section);
        if (!(sectionRaw instanceof Map<?, ?> map)) {
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!allowed.contains(key)) {
                String path = section + "." + key;
                issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, path, doc.lineOf(path),
                        "未知键 `" + path + "`", "允许的键：" + String.join(", ", allowed)));
            }
        }
    }
}
