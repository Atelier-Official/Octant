package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.ParticleParameter;
import cc.wecraft.octant.api.animation.ParticleParameterKind;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;
import cc.wecraft.octant.internal.action.ActionCompilerSupport;
import cc.wecraft.octant.internal.action.ActionLimits;
import cc.wecraft.octant.internal.action.ActionTriggerTypes;
import cc.wecraft.octant.internal.action.StageCatalog;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 离线校验 action/skills/*.yml：复用 {@link ActionCompilerSupport} 产出 ACT001–ACT016
 * 全量诊断，并补充 lint 专用的结构/类型/范围/预设引用检查。
 */
final class ActionLint {

    private static final Set<String> TOP_KEYS = Set.of("schema-version", "module", "namespace", "skills");
    private static final Set<String> SINGLE_KEYS = Set.of(
            "schema-version", "module", "namespace", "trigger", "cost", "target", "pipeline",
            "display-name", "description");
    private static final Set<String> SKILL_KEYS = Set.of(
            "trigger", "cost", "target", "pipeline", "display-name", "description");
    private static final Set<String> SINGLE_METADATA_KEYS = Set.of("schema-version", "module", "namespace");
    private static final Set<String> TRIGGER_KEYS = Set.of("type", "item", "sneak", "interval");
    private static final Set<String> COST_KEYS = Set.of("cooldown", "energy", "permission");
    private static final Set<String> TARGET_KEYS = Set.of(
            "type", "range", "radius", "max-targets", "through-wall", "allow-empty", "center");
    private static final Set<String> TARGET_TYPES = Set.of("self", "nearby", "ray", "area", "party", "marker");
    private static final Set<String> CENTERS = Set.of("caster", "ray-hit", "target");

    private static final Map<String, Set<String>> STAGE_KEYS = new LinkedHashMap<>();

    static {
        STAGE_KEYS.put("damage", Set.of("amount"));
        STAGE_KEYS.put("heal", Set.of("amount"));
        STAGE_KEYS.put("potion", Set.of("effect", "duration", "amplifier", "ambient", "particles"));
        STAGE_KEYS.put("knockback", Set.of("strength", "up", "upward"));
        STAGE_KEYS.put("particle", Set.of(
                "particle", "preset", "count", "offset", "speed", "radius", "height", "turns", "y-offset"));
        STAGE_KEYS.put("sound", Set.of("key", "volume", "pitch"));
        STAGE_KEYS.put("message", Set.of("text"));
        STAGE_KEYS.put("title", Set.of("title", "key", "subtitle", "fade-in", "stay", "fade-out"));
        STAGE_KEYS.put("actionbar", Set.of("text", "key"));
        STAGE_KEYS.put("command", Set.of("command"));
        STAGE_KEYS.put("give-item", Set.of("material", "amount"));
        STAGE_KEYS.put("take-item", Set.of("material", "amount"));
        STAGE_KEYS.put("teleport", Set.of("mode", "range"));
        STAGE_KEYS.put("spawn-entity", Set.of("type"));
        STAGE_KEYS.put("projectile", Set.of("type", "speed"));
        STAGE_KEYS.put("ray", Set.of("range", "through-wall", "max-targets", "allow-empty"));
        STAGE_KEYS.put("area", Set.of("radius", "center", "max-targets", "allow-empty"));
        STAGE_KEYS.put("delay", Set.of("duration"));
        STAGE_KEYS.put("repeat", Set.of("times", "interval"));
        STAGE_KEYS.put("probability", Set.of("chance"));
        STAGE_KEYS.put("require", Set.of("condition", "message"));
        STAGE_KEYS.put("condition", Set.of("condition"));
        STAGE_KEYS.put("set-var", Set.of("name", "value"));
        STAGE_KEYS.put("timeline", Set.of("animation", "preset", "every", "bindings", "sounds"));
    }

    private ActionLint() {
    }

    /**
     * 一次技能出现。{@code line} 为 null 表示编译失败；{@code issues} 是该技能自己的诊断。
     */
    record SkillOutcome(String id, String namespace, String source, ActionLine line, List<LintIssue> issues) {
    }

    record Result(int filesScanned, List<SkillOutcome> outcomes, List<LintIssue> issues,
                  Map<String, ActionLine> compiledSkills) {
    }

    static Result load(Path root, LoadedConfigs configs) {
        return load(root, configs, CustomItemHints.none());
    }

    static Result load(Path root, LoadedConfigs configs, CustomItemHints hints) {
        return load(root, configs, hints, Map.of());
    }

    static Result load(Path root, LoadedConfigs configs, CustomItemHints hints,
                       Map<String, AnimationDefinition> animations) {
        Path directory = root.resolve("action").resolve("skills");
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(directory)) {
            try (var stream = Files.list(directory)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".yml"))
                        .sorted()
                        .forEach(files::add);
            } catch (IOException error) {
                List<LintIssue> issues = List.of(LintIssue.error("LINT_YAML", "action/skills", "", 0,
                        "无法读取 action/skills 目录：" + error.getMessage()));
                return new Result(0, List.of(), issues, Map.of());
            }
        }
        List<LintIssue> issues = new ArrayList<>();
        List<SkillOutcome> outcomes = new ArrayList<>();
        Map<String, String> definedAt = new LinkedHashMap<>();
        Context context = createContext(configs, hints, animations);
        Set<String> referencedPresets = context.referencedPresets();
        Map<String, ActionLine> compiledSkills = new LinkedHashMap<>();

        for (Path file : files) {
            String rel = "action/skills/" + file.getFileName();
            lintFile(file, rel, context, definedAt, outcomes, issues);
        }
        lintUnreferencedPresets(root, configs, referencedPresets, issues);

        for (SkillOutcome outcome : outcomes) {
            if (outcome.line() != null && !compiledSkills.containsKey(outcome.id())) {
                compiledSkills.put(outcome.id(), outcome.line());
            }
        }
        return new Result(files.size(), List.copyOf(outcomes), List.copyOf(issues), compiledSkills);
    }

    private record Context(LoadedConfigs configs, ActionCompilerSupport compiler,
                           ParticlePresetService presets, Set<String> referencedPresets,
                           CustomItemHints hints, Map<String, AnimationDefinition> animations) {
    }

    /**
     * 自定义物品交叉提示的已知集合：仅当技能引用的命名空间已在配方材料/产出或
     * 资产清单中出现时才会告警，避免把 MMOItems 等外部插件命名空间误判为拼写错误。
     */
    record CustomItemHints(Set<String> knownItems, Set<String> knownLower, Set<String> ownedNamespaces) {

        CustomItemHints {
            knownItems = Set.copyOf(knownItems == null ? Set.of() : knownItems);
            Set<String> lower = new LinkedHashSet<>();
            for (String item : knownItems) {
                lower.add(item.toLowerCase(Locale.ROOT));
            }
            knownLower = Set.copyOf(lower);
            Set<String> namespaces = new LinkedHashSet<>();
            for (String namespace : ownedNamespaces == null ? Set.<String>of() : ownedNamespaces) {
                if (namespace != null && !namespace.isBlank()) {
                    namespaces.add(namespace.toLowerCase(Locale.ROOT));
                }
            }
            ownedNamespaces = Set.copyOf(namespaces);
        }

        static CustomItemHints none() {
            return new CustomItemHints(Set.of(), Set.of(), Set.of());
        }

        static CustomItemHints of(Set<String> knownItems, Set<String> ownedNamespaces) {
            return new CustomItemHints(knownItems, Set.of(), ownedNamespaces);
        }

        void warnIfUnknown(YamlDocument doc, String rel, String fullPath, String rawKey,
                           List<LintIssue> issues) {
            if (rawKey == null || rawKey.isBlank()) {
                return;
            }
            String trimmed = rawKey.trim();
            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                return;
            }
            String namespace = trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
            if ("minecraft".equals(namespace) || !ownedNamespaces.contains(namespace)) {
                return;
            }
            if (knownLower.contains(trimmed.toLowerCase(Locale.ROOT))) {
                return;
            }
            List<String> available = knownItems.stream()
                    .filter(item -> item.toLowerCase(Locale.ROOT).startsWith(namespace + ":"))
                    .sorted()
                    .toList();
            issues.add(LintIssue.warning("LINT_CUSTOM_ITEM_UNKNOWN", rel, fullPath, doc.lineOf(fullPath),
                    "技能引用的自定义物品键 `" + trimmed + "` 不在配方材料/产出或资产清单中",
                    "该命名空间已登记物品：" + String.join(", ", available)
                            + "；确认拼写，若由外部插件/运行时动态提供可忽略此告警"));
        }
    }

    private static Context createContext(LoadedConfigs configs, CustomItemHints hints,
                                         Map<String, AnimationDefinition> animations) {
        ActionCompilerSupport compiler = new ActionCompilerSupport(
                new StageCatalog(),
                configs.actionLimits(),
                new OfflineScriptCondition(configs.scriptSettings()));
        ParticlePresetService presets = new SimpleParticlePresetService(
                configs.animationSettings().limits(),
                configs.animationSettings().presets());
        return new Context(configs, compiler, presets, new LinkedHashSet<>(), hints,
                animations == null ? Map.of() : Map.copyOf(animations));
    }

    private static void lintFile(Path file, String rel, Context context,
                                 Map<String, String> definedAt, List<SkillOutcome> outcomes,
                                 List<LintIssue> issues) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return;
        }
        Map<String, Object> root = doc.root();
        boolean hasSkills = root.containsKey("skills");
        boolean hasPipeline = root.containsKey("pipeline");
        if (!hasSkills && !hasPipeline) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, "", 1,
                    "技能文件缺少 `skills` 映射或 `pipeline`", "多技能文件用 skills: {id: {...}}，单技能文件直接写 trigger/cost/target/pipeline"));
            return;
        }
        if (hasSkills && hasPipeline) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, "", 1,
                    "不能同时声明 `skills` 与顶层 `pipeline`", "二选一：多技能映射或单技能文档"));
            return;
        }
        ActionLint.Context fileContext = context;
        if (hasSkills) {
            lintMultiSkill(doc, rel, fileContext, definedAt, outcomes, issues);
        } else {
            lintSingleSkill(doc, rel, fileContext, definedAt, outcomes, issues);
        }
    }

    private static void lintMultiSkill(YamlDocument doc, String rel, Context context,
                                       Map<String, String> definedAt, List<SkillOutcome> outcomes,
                                       List<LintIssue> issues) {
        Map<String, Object> root = doc.root();
        for (String key : root.keySet()) {
            if (!TOP_KEYS.contains(key)) {
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, key, doc.lineOf(key),
                        "未知顶层键 `" + key + "`（action 加载器会忽略）",
                        "允许的键：schema-version, module, namespace, skills"));
            }
        }
        headerIfPresent(doc, rel, issues);
        String namespace = fileNamespace(doc, rel, issues);
        Object skillsRaw = root.get("skills");
        if (!(skillsRaw instanceof Map<?, ?> skills)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, "skills", doc.lineOf("skills"),
                    "skills 必须是映射（技能键: 技能定义）"));
            return;
        }
        if (skills.isEmpty()) {
            issues.add(LintIssue.warning("LINT_EMPTY_FILE", rel, "skills", doc.lineOf("skills"),
                    "skills 映射为空，没有任何技能"));
        }
        for (Map.Entry<?, ?> entry : skills.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String prefix = "skills." + key;
            int line = doc.lineOf(prefix);
            if (key.isBlank() || containsWhitespace(key)) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, prefix, line,
                        "技能键 `" + key + "` 非法（不能为空或包含空白）"));
                continue;
            }
            if (!(entry.getValue() instanceof Map<?, ?> skillRaw)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, prefix, line,
                        "技能定义必须是映射（trigger/cost/target/pipeline）"));
                continue;
            }
            Map<String, Object> skillDoc = stringKeyMap(skillRaw);
            String id = namespace + "/" + key;
            String first = definedAt.putIfAbsent(id, rel + ":" + line);
            if (first != null) {
                issues.add(LintIssue.error("LINT_DUPLICATE_ID", rel, prefix, line,
                        "技能 ID `" + id + "` 重复（首次定义在 " + first + "）",
                        "同一 namespace 下技能键必须唯一，跨文件也会冲突"));
            }
            lintSkillDefinition(doc, rel, prefix, namespace, key, skillDoc, context, outcomes, issues);
        }
    }

    private static void lintSingleSkill(YamlDocument doc, String rel, Context context,
                                        Map<String, String> definedAt, List<SkillOutcome> outcomes,
                                        List<LintIssue> issues) {
        Map<String, Object> root = doc.root();
        for (String key : root.keySet()) {
            if (!SINGLE_KEYS.contains(key)) {
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, key, doc.lineOf(key),
                        "未知顶层键 `" + key + "`（action 编译器会忽略）",
                        "允许的键：" + String.join(", ", new TreeSet<>(SINGLE_KEYS))));
            }
        }
        headerIfPresent(doc, rel, issues);
        String namespace = fileNamespace(doc, rel, issues);
        String filename = rel.substring(rel.lastIndexOf('/') + 1);
        String key = filename.endsWith(".yml") ? filename.substring(0, filename.length() - 4) : filename;
        String id = namespace + "/" + key;
        int line = doc.lineOf("pipeline");
        String first = definedAt.putIfAbsent(id, rel + ":" + line);
        if (first != null) {
            issues.add(LintIssue.error("LINT_DUPLICATE_ID", rel, "", line,
                    "技能 ID `" + id + "` 重复（首次定义在 " + first + "）",
                    "同一 namespace 下技能 ID 必须唯一"));
        }
        lintSkillDefinition(doc, rel, "", namespace, key, root, context, outcomes, issues);
    }

    private static void headerIfPresent(YamlDocument doc, String rel, List<LintIssue> issues) {
        Map<String, Object> root = doc.root();
        Object schemaVersion = root.get("schema-version");
        if (schemaVersion != null) {
            if (!(schemaVersion instanceof Number number) || number.doubleValue() != 1.0D
                    || !Double.isFinite(number.doubleValue())) {
                issues.add(LintIssue.error("LINT_HEADER", rel, "schema-version", doc.lineOf("schema-version"),
                        "schema-version 必须为 1，实际为 " + ConfigLint.describe(schemaVersion)));
            }
        }
        Object module = root.get("module");
        if (module != null && !"action".equals(String.valueOf(module))) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "module", doc.lineOf("module"),
                    "module 必须为 `action`，实际为 " + ConfigLint.describe(module)));
        }
    }

    private static String fileNamespace(YamlDocument doc, String rel, List<LintIssue> issues) {
        Object raw = doc.root().get("namespace");
        if (raw == null) {
            return "default";
        }
        if (!(raw instanceof String text)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, "namespace", doc.lineOf("namespace"),
                    "namespace 必须是字符串，实际为 " + ConfigLint.describe(raw)));
            return "default";
        }
        String namespace = text.trim();
        if (namespace.isEmpty() || containsWhitespace(namespace)) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, "namespace", doc.lineOf("namespace"),
                    "namespace 不能为空或包含空白：" + ConfigLint.describe(raw)));
            return "default";
        }
        return namespace;
    }

    private static void lintSkillDefinition(YamlDocument doc, String rel, String prefix, String namespace,
                                            String key, Map<String, Object> skillDoc, Context context,
                                            List<SkillOutcome> outcomes, List<LintIssue> issues) {
        List<LintIssue> own = new ArrayList<>();
        for (String field : skillDoc.keySet()) {
            if (prefix.isEmpty() && SINGLE_METADATA_KEYS.contains(field)) {
                continue;
            }
            if (!SKILL_KEYS.contains(field)) {
                String path = join(prefix, field);
                own.add(LintIssue.warning("LINT_IGNORED_KEY", rel, path, doc.lineOf(path),
                        "未知技能键 `" + field + "`（action 编译器会忽略）",
                        "允许的键：" + String.join(", ", new TreeSet<>(SKILL_KEYS))));
            }
        }
        for (String meta : List.of("display-name", "description")) {
            Object value = skillDoc.get(meta);
            if (value != null && !(value instanceof String)) {
                String path = join(prefix, meta);
                own.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        meta + " 必须是字符串，实际为 " + ConfigLint.describe(value)));
            }
        }
        lintTrigger(doc, rel, prefix, skillDoc.get("trigger"), own, issues);
        checkTriggerCustomItem(doc, rel, prefix, skillDoc.get("trigger"), context.hints(), own);
        lintCost(doc, rel, prefix, skillDoc.get("cost"), own, issues);
        lintTarget(doc, rel, prefix, skillDoc.get("target"), skillDoc, context.configs().actionLimits(), own);

        String id = namespace + "/" + key;
        Map<String, Integer> lineIndex = prefix.isEmpty() ? doc.lines() : doc.forPrefix(prefix);
        ActionDefinition definition = new ActionDefinition(id, namespace, rel, skillDoc, lineIndex);
        List<ActionDiagnostic> diagnostics = context.compiler().diagnose(definition);
        for (ActionDiagnostic diagnostic : diagnostics) {
            String fullPath = join(prefix, diagnostic.path());
            int line = diagnostic.line() > 0 ? diagnostic.line() : doc.lineOf(fullPath);
            own.add(LintIssue.error(diagnostic.code(), rel, fullPath, line,
                    diagnostic.message(), diagnostic.suggestion()));
        }

        ActionLine compiled = null;
        if (diagnostics.isEmpty()) {
            try {
                compiled = context.compiler().compile(definition);
            } catch (RuntimeException error) {
                own.add(LintIssue.error("ACT000", rel, prefix, doc.lineOf(prefix),
                        "编译异常：" + error.getMessage()));
            }
        }
        if (compiled != null) {
            lintStages(doc, rel, prefix, compiled.stages(), "pipeline", context, own);
        }
        issues.addAll(own);
        outcomes.add(new SkillOutcome(id, namespace, rel, compiled, List.copyOf(own)));
    }

    private static void checkTriggerCustomItem(YamlDocument doc, String rel, String prefix, Object raw,
                                               CustomItemHints hints, List<LintIssue> issues) {
        if (!(raw instanceof Map<?, ?> trigger)) {
            return;
        }
        Object item = trigger.get("item");
        if (item instanceof String text) {
            hints.warnIfUnknown(doc, rel, join(prefix, "trigger.item"), text, issues);
        }
    }

    private static void lintTrigger(YamlDocument doc, String rel, String prefix, Object raw,
                                    List<LintIssue> issues, List<LintIssue> allIssues) {
        String base = join(prefix, "trigger");
        if (raw == null) {
            return;
        }
        if (raw instanceof String text) {
            String value = text.trim().toLowerCase(Locale.ROOT);
            String canonical = ActionTriggerTypes.canonical(value);
            if (!ActionTriggerTypes.BUILTIN.contains(canonical)) {
                issues.add(LintIssue.warning("LINT_UNKNOWN_TRIGGER", rel, base, doc.lineOf(base),
                        "未知触发器 `" + text + "`（内置触发器之外可能是下游自定义触发器）",
                        "内置触发器：" + String.join(", ", ActionTriggerTypes.BUILTIN)));
            } else if (!canonical.equals(value)) {
                issues.add(LintIssue.warning("LINT_INVALID_VALUE", rel, base, doc.lineOf(base),
                        "字符串触发器 `" + text + "` 不会做 on-* 别名归一化，运行时为 `" + value + "`，不会命中 `" + canonical + "`",
                        "改用短名 `" + canonical + "`，或写 `trigger: {type: " + text + "}`"));
            }
            return;
        }
        if (!(raw instanceof Map<?, ?> triggerMap)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, base, doc.lineOf(base),
                    "trigger 必须是字符串或映射，实际为 " + ConfigLint.describe(raw)));
            return;
        }
        for (Map.Entry<?, ?> entry : triggerMap.entrySet()) {
            String field = String.valueOf(entry.getKey());
            String path = base + "." + field;
            if (!TRIGGER_KEYS.contains(field)) {
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, path, doc.lineOf(path),
                        "未知 trigger 键 `" + field + "`（编译器会忽略）",
                        "允许的键：type, item, sneak, interval"));
                continue;
            }
            Object value = entry.getValue();
            switch (field) {
                case "type" -> {
                    if (!(value instanceof String text)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "trigger.type 必须是字符串，实际为 " + ConfigLint.describe(value)));
                    } else {
                        String canonical = ActionTriggerTypes.canonical(text);
                        if (!ActionTriggerTypes.BUILTIN.contains(canonical)) {
                            issues.add(LintIssue.warning("LINT_UNKNOWN_TRIGGER", rel, path, doc.lineOf(path),
                                    "未知触发器 `" + text + "`（内置触发器之外可能是下游自定义触发器）",
                                    "内置触发器：" + String.join(", ", ActionTriggerTypes.BUILTIN)));
                        }
                    }
                }
                case "item" -> {
                    if (!(value instanceof String)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "trigger.item 必须是字符串，实际为 " + ConfigLint.describe(value)));
                    }
                }
                case "sneak" -> {
                    if (!(value instanceof Boolean)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "trigger.sneak 必须是 true/false，实际为 " + ConfigLint.describe(value)));
                    }
                }
                case "interval" -> {
                    Long ticks = parseTicksLenient(value);
                    if (value instanceof Number number && ticks != null && number.doubleValue() < 0.0D) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "trigger.interval 不能为负数"));
                    }
                }
                default -> {
                }
            }
        }
    }

    private static void lintCost(YamlDocument doc, String rel, String prefix, Object raw,
                                 List<LintIssue> issues, List<LintIssue> allIssues) {
        String base = join(prefix, "cost");
        if (raw == null) {
            return;
        }
        if (!(raw instanceof Map<?, ?> costMap)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, base, doc.lineOf(base),
                    "cost 必须是映射（cooldown/energy/permission），实际为 " + ConfigLint.describe(raw)));
            return;
        }
        for (Map.Entry<?, ?> entry : costMap.entrySet()) {
            String field = String.valueOf(entry.getKey());
            String path = base + "." + field;
            if (!COST_KEYS.contains(field)) {
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, path, doc.lineOf(path),
                        "未知 cost 键 `" + field + "`（编译器会忽略）",
                        "允许的键：cooldown, energy, permission"));
                continue;
            }
            Object value = entry.getValue();
            switch (field) {
                case "energy" -> {
                    if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "cost.energy 必须是非负整数，实际为 " + ConfigLint.describe(value)));
                    } else if (number.doubleValue() < 0.0D || number.doubleValue() != Math.rint(number.doubleValue())) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "cost.energy 必须是非负整数，实际为 " + value,
                                "运行时会把负数静默钳制为 0、小数截断，建议直接写合法整数"));
                    }
                }
                case "permission" -> {
                    if (!(value instanceof String)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "cost.permission 必须是字符串，实际为 " + ConfigLint.describe(value)));
                    }
                }
                case "cooldown" -> {
                    if (value instanceof Number number && number.doubleValue() < 0.0D) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "cost.cooldown 不能为负数"));
                    } else if (value instanceof String text && text.trim().startsWith("-")) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "cost.cooldown 不能为负数"));
                    }
                }
                default -> {
                }
            }
        }
    }

    private static void lintTarget(YamlDocument doc, String rel, String prefix, Object raw,
                                   Map<String, Object> skillDoc, ActionLimits limits, List<LintIssue> issues) {
        String base = join(prefix, "target");
        if (raw == null) {
            return;
        }
        if (raw instanceof String text) {
            String normalized = text.trim().toLowerCase(Locale.ROOT);
            if (!TARGET_TYPES.contains(normalized)) {
                // 编译器会报 ACT006；这里不重复报。
            }
            return;
        }
        if (!(raw instanceof Map<?, ?> targetMap)) {
            return;
        }
        for (Map.Entry<?, ?> entry : targetMap.entrySet()) {
            String field = String.valueOf(entry.getKey());
            String path = base + "." + field;
            if (!TARGET_KEYS.contains(field)) {
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, path, doc.lineOf(path),
                        "未知 target 键 `" + field + "`（编译器会忽略）",
                        "允许的键：type, range, radius, max-targets, through-wall, allow-empty, center"));
                continue;
            }
            Object value = entry.getValue();
            switch (field) {
                case "range", "radius" -> {
                    if (!(value instanceof Number number)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "target." + field + " 必须是正数，实际为 " + ConfigLint.describe(value)));
                    } else if (!Double.isFinite(number.doubleValue()) || number.doubleValue() <= 0.0D) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "target." + field + " 必须 > 0，实际为 " + value,
                                "运行时非正数会被静默替换为默认值"));
                    }
                }
                case "max-targets" -> {
                    if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())
                            || number.doubleValue() != Math.rint(number.doubleValue())) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "target.max-targets 必须是正整数，实际为 " + ConfigLint.describe(value)));
                    } else if (number.longValue() <= 0L) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                                "target.max-targets 必须 > 0，实际为 " + number.longValue(),
                                "运行时非正数会被静默替换为默认值"));
                    }
                }
                case "through-wall", "allow-empty" -> {
                    if (!(value instanceof Boolean)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "target." + field + " 必须是 true/false，实际为 " + ConfigLint.describe(value)));
                    }
                }
                case "center" -> {
                    if (!(value instanceof String text)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "target.center 必须是字符串，实际为 " + ConfigLint.describe(value)));
                    } else if (!CENTERS.contains(text.trim().toLowerCase(Locale.ROOT))) {
                        issues.add(LintIssue.warning("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                                "未知 target.center `" + text + "`（运行时按 caster 处理）",
                                "可用：caster / ray-hit / target"));
                    }
                }
                case "type" -> {
                    Object targetType = value;
                    if (!(targetType instanceof String text)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                                "target.type 必须是字符串，实际为 " + ConfigLint.describe(value)));
                    } else if (!TARGET_TYPES.contains(text.trim().toLowerCase(Locale.ROOT))) {
                        // 编译器会报 ACT006；不重复报。
                    }
                }
                default -> {
                }
            }
        }
    }

    private static void lintStages(YamlDocument doc, String rel, String prefix, List<ActionStage> stages,
                                   String stageBase, Context context, List<LintIssue> issues) {
        for (int index = 0; index < stages.size(); index++) {
            ActionStage stage = stages.get(index);
            String stagePath = stageBase + "[" + index + "]";
            String paramBase = stagePath + "." + stage.type();
            String fullParamBase = join(prefix, paramBase);
            Set<String> known = STAGE_KEYS.get(stage.type());
            if (known != null) {
                for (String key : stage.parameters().keySet()) {
                    if (!known.contains(key)) {
                        String full = fullParamBase + "." + key;
                        issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, full, doc.lineOf(full),
                                "阶段 `" + stage.type() + "` 不读取参数 `" + key + "`（可能拼写错误或旧版字段）",
                                "允许的参数：" + String.join(", ", new TreeSet<>(known))));
                    }
                }
            }
            if ("give-item".equals(stage.type()) || "take-item".equals(stage.type())) {
                Object material = stage.parameters().get("material");
                if (material instanceof String text && !text.isBlank()) {
                    String trimmed = text.trim();
                    int colon = trimmed.indexOf(':');
                    String namespace = colon > 0 ? trimmed.substring(0, colon).toLowerCase(Locale.ROOT) : "";
                    if (colon > 0 && !"minecraft".equals(namespace)) {
                        String fullPath = fullParamBase + ".material";
                        issues.add(LintIssue.warning("LINT_CUSTOM_ITEM_MATERIAL", rel, fullPath,
                                doc.lineOf(fullPath),
                                "阶段 `" + stage.type() + "` 的 material 只接受原版 Bukkit 材质，"
                                        + "自定义物品键 `" + trimmed + "` 在运行时无法解析",
                                "改用原版材质键（如 minecraft:iron_ingot 或 iron_ingot）；"
                                        + "自定义物品发放需由下游/命令处理"));
                    }
                }
            }
            if ("particle".equals(stage.type())) {
                lintParticleStage(doc, rel, fullParamBase, stage, context, issues);
            }
            if ("timeline".equals(stage.type())) {
                lintTimelineStage(doc, rel, fullParamBase, stage, context, issues);
            }
            if ("probability".equals(stage.type())) {
                Object chance = stage.parameters().get("chance");
                if (chance != null && (!(chance instanceof Number number) || !Double.isFinite(number.doubleValue()))) {
                    issues.add(LintIssue.error("LINT_TYPE", rel, fullParamBase + ".chance",
                            doc.lineOf(fullParamBase + ".chance"),
                            "probability.chance 必须是 0..1 的数字，实际为 " + ConfigLint.describe(chance)));
                }
            }
            if ("condition".equals(stage.type())) {
                lintStages(doc, rel, prefix, stage.children(), stagePath + ".condition.then", context, issues);
                lintStages(doc, rel, prefix, stage.elseChildren(), stagePath + ".condition.else", context, issues);
            } else if (!stage.children().isEmpty()) {
                lintStages(doc, rel, prefix, stage.children(), stagePath + ".pipeline", context, issues);
            }
        }
    }

    private static void lintParticleStage(YamlDocument doc, String rel, String paramBase, ActionStage stage,
                                          Context context, List<LintIssue> issues) {
        Object presetRaw = stage.parameters().get("preset");
        if (presetRaw == null) {
            return;
        }
        if (!(presetRaw instanceof String presetName)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, paramBase + ".preset", doc.lineOf(paramBase + ".preset"),
                    "particle.preset 必须是字符串，实际为 " + ConfigLint.describe(presetRaw)));
            return;
        }
        String name = presetName.trim();
        if (name.isEmpty()) {
            return;
        }
        Optional<ParticlePreset> found = context.presets().find(name);
        if (found.isEmpty()) {
            issues.add(LintIssue.error("PRESET_UNKNOWN", rel, paramBase + ".preset",
                    doc.lineOf(paramBase + ".preset"),
                    "未知粒子预设：" + name,
                    "可用预设：" + String.join(", ", context.presets().ids())
                            + "；可在 modules/animation.yml 的 presets 中声明"));
            return;
        }
        context.referencedPresets().add(found.get().id());
        Map<String, Object> overrides = new LinkedHashMap<>();
        for (var parameter : found.get().parameters()) {
            if (stage.parameters().containsKey(parameter.name())) {
                overrides.put(parameter.name(), stage.parameters().get(parameter.name()));
            }
        }
        try {
            ResolvedParticlePreset resolved = context.presets().resolve(name, overrides);
            // 解析通过：记录引用，交给模拟器执行时再次走同一条 resolve 路径。
            if (resolved.count() <= 0) {
                throw new AnimationException("PRESET_LIMIT", "预设粒子数必须 > 0");
            }
        } catch (AnimationException error) {
            String path = paramBase;
            String detail = error.getMessage() == null ? "" : error.getMessage();
            if (error.code().equals("PRESET_PARAMETER_INVALID") && detail.contains("参数 ")) {
                String after = detail.substring(detail.indexOf("参数 ") + 3);
                int space = after.indexOf(' ');
                if (space > 0) {
                    String key = after.substring(0, space);
                    if (stage.parameters().containsKey(key)) {
                        path = paramBase + "." + key;
                    }
                }
            } else if (error.code().equals("PRESET_LIMIT")) {
                path = paramBase + ".count";
            }
            issues.add(LintIssue.error(error.code(), rel, path, doc.lineOf(path),
                    detail, "检查 particle 覆盖参数是否满足预设 schema 与 modules/animation.yml 的 limits"));
        }
    }

    private static void lintTimelineStage(YamlDocument doc, String rel, String paramBase, ActionStage stage,
                                          Context context, List<LintIssue> issues) {
        Map<String, Object> params = stage.parameters();
        AnimationDefinition definition = null;
        Object animationRaw = params.get("animation");
        if (animationRaw != null && !(animationRaw instanceof String)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, paramBase + ".animation",
                    doc.lineOf(paramBase + ".animation"),
                    "timeline.animation 必须是字符串，实际为 " + ConfigLint.describe(animationRaw)));
        } else if (animationRaw instanceof String animationName && !animationName.isBlank()) {
            String raw = animationName.trim().toLowerCase(Locale.ROOT);
            String canonical = raw.contains(":") ? raw : "octant:" + raw;
            definition = context.animations().get(canonical);
            if (definition == null) {
                issues.add(LintIssue.error("ANIMATION_UNKNOWN", rel, paramBase + ".animation",
                        doc.lineOf(paramBase + ".animation"),
                        "未知时间线：" + animationName.trim(),
                        "可用时间线：" + (context.animations().isEmpty() ? "（未加载 animations/*.yml）"
                                : String.join(", ", new TreeSet<>(context.animations().keySet())))
                                + "；短名按 octant: 命名空间解析"));
            } else if (definition.loop()) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, paramBase + ".animation",
                        doc.lineOf(paramBase + ".animation"),
                        "循环时间线 `" + definition.id() + "` 不能用于阻塞式 timeline 阶段",
                        "改用非循环时间线；循环时间线请通过 AnimationService.play 由代码管理句柄"));
            }
        }

        ParticlePreset preset = null;
        Object presetRaw = params.get("preset");
        if (presetRaw != null && !(presetRaw instanceof String)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, paramBase + ".preset",
                    doc.lineOf(paramBase + ".preset"),
                    "timeline.preset 必须是字符串，实际为 " + ConfigLint.describe(presetRaw)));
        } else if (presetRaw instanceof String presetName && !presetName.isBlank()) {
            String name = presetName.trim();
            Optional<ParticlePreset> found = context.presets().find(name);
            if (found.isEmpty()) {
                issues.add(LintIssue.error("PRESET_UNKNOWN", rel, paramBase + ".preset",
                        doc.lineOf(paramBase + ".preset"),
                        "未知粒子预设：" + name,
                        "可用预设：" + String.join(", ", context.presets().ids())
                                + "；可在 modules/animation.yml 的 presets 中声明"));
            } else {
                preset = found.get();
                context.referencedPresets().add(preset.id());
                try {
                    ResolvedParticlePreset resolved = context.presets().resolve(preset.id(), Map.of());
                    if (resolved.count() <= 0) {
                        throw new AnimationException("PRESET_LIMIT", "预设粒子数必须 > 0");
                    }
                } catch (AnimationException error) {
                    String detail = error.getMessage() == null ? "" : error.getMessage();
                    issues.add(LintIssue.error(error.code(), rel, paramBase + ".preset",
                            doc.lineOf(paramBase + ".preset"), detail,
                            "检查 timeline.preset 的默认参数是否满足预设 schema 与 modules/animation.yml 的 limits"));
                }
            }
        }

        lintTimelineSounds(doc, rel, paramBase, params, definition, issues);

        Object bindingsRaw = params.get("bindings");
        if (bindingsRaw == null) {
            return;
        }
        if (!(bindingsRaw instanceof Map<?, ?> bindings)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, paramBase + ".bindings",
                    doc.lineOf(paramBase + ".bindings"),
                    "timeline.bindings 必须是「预设参数: 轨道名」映射，实际为 "
                            + ConfigLint.describe(bindingsRaw)));
            return;
        }
        for (Map.Entry<?, ?> entry : bindings.entrySet()) {
            String rawParam = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
            String bindingPath = paramBase + ".bindings." + rawParam;
            if (!(entry.getValue() instanceof String trackName) || trackName.isBlank()) {
                issues.add(LintIssue.error("LINT_TYPE", rel, bindingPath, doc.lineOf(bindingPath),
                        "timeline.bindings." + rawParam + " 必须是非空轨道名字符串",
                        "例如 `radius: radius`"));
                continue;
            }
            if (preset == null) {
                continue;
            }
            Optional<ParticleParameter> parameterOpt = preset.parameter(rawParam);
            if (parameterOpt.isEmpty()) {
                issues.add(LintIssue.error("PRESET_PARAMETER_UNKNOWN", rel, bindingPath,
                        doc.lineOf(bindingPath),
                        "预设 " + preset.id() + " 不支持参数 " + rawParam,
                        "可用参数：" + String.join(", ", preset.parameters().stream()
                                .map(ParticleParameter::name).toList())));
                continue;
            }
            ParticleParameter schema = parameterOpt.get();
            if (schema.kind() == ParticleParameterKind.PARTICLE) {
                issues.add(LintIssue.error("PRESET_PARAMETER_INVALID", rel, bindingPath,
                        doc.lineOf(bindingPath),
                        "粒子参数 " + rawParam + " 不能绑定时间线轨道",
                        "时间线轨道只驱动数值参数；粒子类型请直接写在预设中"));
                continue;
            }
            if (definition == null) {
                continue;
            }
            Optional<AnimationTrack> trackOpt = definition.track(trackName.trim().toLowerCase(Locale.ROOT));
            if (trackOpt.isEmpty()) {
                issues.add(LintIssue.error("LINT_UNKNOWN_TRACK", rel, bindingPath, doc.lineOf(bindingPath),
                        "时间线 " + definition.id() + " 没有轨道 " + trackName.trim(),
                        "可用轨道：" + String.join(", ", definition.tracks().stream()
                                .map(AnimationTrack::name).toList())));
                continue;
            }
            AnimationTrack track = trackOpt.get();
            String rangeProblem = timelineBindingRangeProblem(schema, track, definition);
            if (rangeProblem != null) {
                issues.add(LintIssue.error("PRESET_PARAMETER_INVALID", rel, bindingPath,
                        doc.lineOf(bindingPath), rangeProblem,
                        "调整轨道关键帧使采样值落在参数 " + rawParam + " 的 "
                                + schema.min() + ".." + schema.max() + "（整数参数按四舍五入校验）"));
            }
        }
    }

    private static void lintTimelineSounds(YamlDocument doc, String rel, String paramBase,
                                           Map<String, Object> params, AnimationDefinition definition,
                                           List<LintIssue> issues) {
        Object soundsRaw = params.get("sounds");
        if (soundsRaw == null) {
            return;
        }
        String base = paramBase + ".sounds";
        if (!(soundsRaw instanceof List<?> list)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, base, doc.lineOf(base),
                    "timeline.sounds 必须是音效提示列表，实际为 " + ConfigLint.describe(soundsRaw),
                    "例如 `sounds: [{ at: 0, key: entity.blaze.shoot, volume: 1.0, pitch: 0.8 }]`"));
            return;
        }
        java.util.Set<String> allowed = java.util.Set.of("at", "key", "volume", "pitch");
        for (int index = 0; index < list.size(); index++) {
            Object item = list.get(index);
            String cuePath = base + "[" + index + "]";
            if (!(item instanceof Map<?, ?> cue)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, cuePath, doc.lineOf(cuePath),
                        "音效提示必须是映射，实际为 " + ConfigLint.describe(item),
                        "每项包含必填 `at`（tick）与 `key`，可选 `volume` 0..10、`pitch` 0.5..2"));
                continue;
            }
            for (Object rawKey : cue.keySet()) {
                String field = String.valueOf(rawKey);
                if (!allowed.contains(field)) {
                    String fieldPath = cuePath + "." + field;
                    issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, fieldPath, doc.lineOf(fieldPath),
                            "时间线音效提示不读取字段 `" + field + "`（可能拼写错误）",
                            "允许的字段：at、key、volume、pitch"));
                }
            }
            String keyPath = cuePath + ".key";
            if (!cue.containsKey("key")) {
                issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, keyPath, doc.lineOf(keyPath),
                        "音效提示缺少 key", "例如 `key: entity.blaze.shoot`"));
            } else if (!(cue.get("key") instanceof String keyName) || keyName.isBlank()) {
                issues.add(LintIssue.error("LINT_TYPE", rel, keyPath, doc.lineOf(keyPath),
                        "音效 key 必须是非空字符串"));
            }
            String atPath = cuePath + ".at";
            if (!cue.containsKey("at")) {
                issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, atPath, doc.lineOf(atPath),
                        "音效提示缺少 at", "例如 `at: 0` 表示时间线 tick 0 触发"));
            } else if (!(cue.get("at") instanceof Number atNumber)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, atPath, doc.lineOf(atPath),
                        "音效提示 at 必须是整数 tick，实际为 " + ConfigLint.describe(cue.get("at"))));
            } else {
                double tick = atNumber.doubleValue();
                if (!Double.isFinite(tick) || tick != Math.rint(tick) || tick < 0.0D || tick > 72000.0D) {
                    issues.add(LintIssue.error("LINT_RANGE", rel, atPath, doc.lineOf(atPath),
                            "音效提示 at 必须是 0..72000 的整数 tick，实际为 " + ConfigLint.describe(cue.get("at"))));
                } else if (definition != null && tick > definition.durationTicks()) {
                    issues.add(LintIssue.error("LINT_RANGE", rel, atPath, doc.lineOf(atPath),
                            "音效提示 at=" + (long) tick + " 超出时间线 " + definition.id()
                                    + " 时长 " + definition.durationTicks() + " tick",
                            "at 必须在 0.." + definition.durationTicks() + " 内"));
                }
            }
            lintTimelineSoundNumber(doc, rel, cue, "volume", 0.0D, 10.0D, cuePath, issues);
            lintTimelineSoundNumber(doc, rel, cue, "pitch", 0.5D, 2.0D, cuePath, issues);
        }
    }

    private static void lintTimelineSoundNumber(YamlDocument doc, String rel, Map<?, ?> cue,
                                                String field, double min, double max,
                                                String cuePath, List<LintIssue> issues) {
        if (!cue.containsKey(field)) {
            return;
        }
        Object raw = cue.get(field);
        String path = cuePath + "." + field;
        if (!(raw instanceof Number number)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                    "音效提示 " + field + " 必须是数值，实际为 " + ConfigLint.describe(raw)));
            return;
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value < min || value > max) {
            issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                    "音效提示 " + field + " 必须在 " + min + ".." + max + " 内，实际为 "
                            + ConfigLint.describe(raw)));
        }
    }

    private static String timelineBindingRangeProblem(ParticleParameter schema, AnimationTrack track,
                                                      AnimationDefinition definition) {
        java.util.SortedSet<Long> ticks = new TreeSet<>();
        ticks.add(0L);
        ticks.add(definition.durationTicks());
        for (var keyframe : track.keyframes()) {
            ticks.add(keyframe.tick());
        }
        for (long tick : ticks) {
            double raw = track.sample(tick);
            if (!Double.isFinite(raw)) {
                return "轨道 " + track.name() + " 在 tick " + tick + " 采样值不是有限数";
            }
            double value = schema.kind() == ParticleParameterKind.INTEGER ? Math.round(raw) : raw;
            if (value < schema.min() || value > schema.max()) {
                return "轨道 " + track.name() + " 在 tick " + tick + " 取值 " + value
                        + " 超出参数范围 " + schema.min() + ".." + schema.max();
            }
        }
        return null;
    }

    private static void lintUnreferencedPresets(Path root, LoadedConfigs configs,
                                                Set<String> referencedPresets, List<LintIssue> issues) {
        List<ParticlePreset> custom = configs.animationSettings().presets();
        if (custom.isEmpty()) {
            return;
        }
        Map<String, Integer> lines = Map.of();
        Path animationFile = root.resolve("modules").resolve("animation.yml");
        if (Files.isRegularFile(animationFile)) {
            YamlDocument doc = YamlDocument.load(animationFile, "modules/animation.yml");
            if (doc.valid()) {
                lines = doc.lines();
            }
        }
        for (ParticlePreset preset : custom) {
            if (referencedPresets.contains(preset.id())) {
                continue;
            }
            String rawKey = configs.presetSourceKeys().getOrDefault(preset.id(),
                    preset.id().startsWith("octant:") ? preset.id().substring("octant:".length()) : preset.id());
            String path = "presets." + rawKey;
            int line = lines.getOrDefault(path, 1);
            issues.add(LintIssue.warning("LINT_UNREFERENCED", "modules/animation.yml", path, line,
                    "自定义粒子预设 `" + preset.id() + "` 未被任何 action 技能引用",
                    "在技能 particle.preset 中引用（可用短名 `" + rawKey + "`），或删除该预设；若仅由代码/命令使用可忽略此告警"));
        }
    }

    private static Map<String, Object> stringKeyMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private static Long parseTicksLenient(Object raw) {
        if (raw instanceof Number number) {
            return Math.round(number.doubleValue());
        }
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return null;
        }
        try {
            if (text.endsWith("ms")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 2)) / 50.0D);
            }
            if (text.endsWith("t")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 1)));
            }
            if (text.endsWith("s")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 20.0D);
            }
            if (text.endsWith("m")) {
                return Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 1200.0D);
            }
            return Math.round(Double.parseDouble(text));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean containsWhitespace(String text) {
        for (int index = 0; index < text.length(); index++) {
            if (Character.isWhitespace(text.charAt(index))) {
                return true;
            }
        }
        return false;
    }

    private static String join(String prefix, String path) {
        if (prefix == null || prefix.isEmpty()) {
            return path == null ? "" : path;
        }
        if (path == null || path.isEmpty()) {
            return prefix;
        }
        return prefix + "." + path;
    }
}
