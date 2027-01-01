package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionCompiler;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionException;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.ActionTarget;
import cc.wecraft.octant.api.action.StageDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 纯解析编译器。
 *
 * <p>不依赖 Bukkit，输入约定为 YAML 归一化后的 Map。校验分三层：结构
 * （pipeline/嵌套）、参数（必填与范围）、资源上限（阶段数/深度/目标数）。
 * 所有诊断一次收集，避免修一个错再跑一次。</p>
 */
public final class ActionCompilerSupport implements ActionCompiler {

    private final StageCatalog catalog;
    private final ActionLimits limits;
    private final RequireCondition requireCondition;

    public ActionCompilerSupport(StageCatalog catalog, ActionLimits limits) {
        this(catalog, limits, null);
    }

    /**
     * @param requireCondition script 条件校验钩子；{@code null} 等价于 script 未启用
     */
    public ActionCompilerSupport(StageCatalog catalog, ActionLimits limits, RequireCondition requireCondition) {
        this.catalog = catalog;
        this.limits = limits;
        this.requireCondition = requireCondition;
    }

    @Override
    public ActionLine compile(ActionDefinition definition) throws ActionException {
        CompileResult result = parse(definition);
        if (!result.diagnostics.isEmpty()) {
            throw new ActionException(result.diagnostics);
        }
        return result.line;
    }

    @Override
    public List<ActionDiagnostic> diagnose(ActionDefinition definition) {
        return List.copyOf(parse(definition).diagnostics);
    }

    @Override
    public void invalidate(String id) {
        // 当前编译无缓存；保留接口是为了后续加缓存时不改调用方。
    }

    private CompileResult parse(ActionDefinition definition) {
        List<ActionDiagnostic> diagnostics = new ArrayList<>();
        Map<String, Object> document = definition.document();

        String namespace = definition.namespace();
        Object namespaceValue = document.get("namespace");
        if (namespace.isBlank() && namespaceValue != null) {
            namespace = String.valueOf(namespaceValue);
        }

        TriggerSpec trigger = parseTrigger(document.get("trigger"), diagnostics);
        long cooldownTicks = 0L;
        int energy = 0;
        String permission = "";
        Object costValue = document.get("cost");
        if (costValue != null) {
            Map<String, Object> cost = map(costValue);
            cooldownTicks = parseTicks(cost.get("cooldown"), 0L, "cost.cooldown", diagnostics);
            energy = (int) Math.max(0L, number(cost.get("energy"), 0L));
            Object permissionValue = cost.get("permission");
            permission = permissionValue == null ? "" : String.valueOf(permissionValue).trim();
        }

        ActionTarget target = parseTarget(document.get("target"), diagnostics);
        if (target.maxTargets() > limits.maxTargets()) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT011", "target.max-targets",
                    "目标上限 " + target.maxTargets() + " 超过模块上限 " + limits.maxTargets(),
                    "调低 max-targets 或提高 action.yml 的 limits.max-targets"));
        }

        List<Object> pipelineValue = list(document.get("pipeline"));
        if (pipelineValue == null || pipelineValue.isEmpty()) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT007", "pipeline",
                    "缺少非空 pipeline",
                    "至少写一个阶段，例如 `- message: {text: \"hello\"}`"));
        }

        Counter counter = new Counter();
        List<ActionStage> stages = new ArrayList<>();
        if (pipelineValue != null) {
            for (int index = 0; index < pipelineValue.size(); index++) {
                ActionStage stage = parseStage(
                        pipelineValue.get(index),
                        "pipeline[" + index + "]",
                        1,
                        counter,
                        diagnostics);
                if (stage != null) {
                    stages.add(stage);
                }
            }
        }

        if (counter.value > limits.maxStages()) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT005", "pipeline",
                    "阶段总数 " + counter.value + " 超过上限 " + limits.maxStages(),
                    "拆分技能或提高 limits.max-stages"));
        }

        ActionLine line = new ActionLine(
                definition.id(),
                namespace,
                definition.source(),
                trigger.type,
                trigger.item,
                trigger.sneak,
                trigger.intervalTicks,
                cooldownTicks,
                energy,
                permission,
                target,
                stages,
                counter.value);
        List<ActionDiagnostic> located = new ArrayList<>(diagnostics.size());
        for (ActionDiagnostic diagnostic : diagnostics) {
            located.add(diagnostic.line() > 0
                    ? diagnostic
                    : new ActionDiagnostic(
                            diagnostic.code(),
                            diagnostic.path(),
                            diagnostic.message(),
                            diagnostic.suggestion(),
                            lineFor(definition.lineIndex(), diagnostic.path())));
        }
        return new CompileResult(line, located);
    }

    private static int lineFor(Map<String, Integer> index, String path) {
        if (index == null || index.isEmpty() || path == null || path.isBlank()) {
            return 0;
        }
        String candidate = path;
        while (!candidate.isBlank()) {
            Integer line = index.get(candidate);
            if (line != null) {
                return line;
            }
            int dot = candidate.lastIndexOf('.');
            if (dot < 0) {
                break;
            }
            candidate = candidate.substring(0, dot);
        }
        return 0;
    }

    private ActionStage parseStage(
            Object raw,
            String path,
            int depth,
            Counter counter,
            List<ActionDiagnostic> diagnostics) {

        if (depth > limits.maxDepth()) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT004", path,
                    "嵌套深度 " + depth + " 超过上限 " + limits.maxDepth(),
                    "减少 repeat/probability/condition 的嵌套层数"));
            return null;
        }
        if (!(raw instanceof Map<?, ?>)) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT001", path,
                    "阶段必须是 `阶段名: {参数}` 形式的映射",
                    "检查缩进和短横线"));
            return null;
        }

        Map<String, Object> entry = map(raw);
        String type;
        Object payload;
        if (entry.get("type") instanceof String explicitType && !explicitType.isBlank()) {
            type = explicitType.trim().toLowerCase(Locale.ROOT);
            payload = entry.get("params");
        } else {
            type = "";
            payload = null;
            for (Map.Entry<String, Object> candidate : entry.entrySet()) {
                String key = candidate.getKey();
                if ("continue-on-error".equals(key) || "pipeline".equals(key) || "children".equals(key)) {
                    continue;
                }
                type = key.trim().toLowerCase(Locale.ROOT);
                payload = candidate.getValue();
                break;
            }
        }

        if (type.isBlank()) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT001", path,
                    "缺少阶段类型",
                    "写成 `- damage: {amount: 4}` 或 `type: damage`"));
            return null;
        }

        counter.value++;
        if (!catalog.supports(type)) {
            diagnostics.add(new ActionDiagnostic(
                    "ACT001", path + "." + type,
                    "未知阶段 `" + type + "`",
                    "用 `/octant action stages` 查看内置阶段，或检查拼写"));
            return null;
        }

        Map<String, Object> params = payload == null ? new LinkedHashMap<>() : map(payload);
        boolean continueOnError = bool(entry.get("continue-on-error"), bool(params.get("continue-on-error"), false));
        params.remove("continue-on-error");

        Object pipelineRaw = params.remove("pipeline");
        Object childrenRaw = params.remove("children");
        Object rawChildren = pipelineRaw != null ? pipelineRaw : childrenRaw;

        List<ActionStage> children = new ArrayList<>();
        List<ActionStage> elseChildren = new ArrayList<>();
        if ("condition".equals(type)) {
            Object thenRaw = params.remove("then");
            Object elseRaw = params.remove("else");
            if (thenRaw != null && rawChildren != null) {
                diagnostics.add(new ActionDiagnostic(
                        "ACT003", path + ".condition.then",
                        "then 与 pipeline 不能同时配置",
                        "只保留 then（推荐）或用 pipeline 作为 then 别名"));
            }
            Object effectiveThen = thenRaw != null ? thenRaw : rawChildren;
            boolean thenSpecified = effectiveThen != null;
            List<Object> thenItems = list(effectiveThen);
            if (thenSpecified && thenItems == null) {
                diagnostics.add(new ActionDiagnostic(
                        "ACT003", path + ".condition.then",
                        "then 必须是阶段列表",
                        "写成 `then: [ ... ]`，每个元素是一个阶段"));
            } else if (thenItems != null) {
                for (int index = 0; index < thenItems.size(); index++) {
                    ActionStage child = parseStage(
                            thenItems.get(index),
                            path + ".condition.then[" + index + "]",
                            depth + 1,
                            counter,
                            diagnostics);
                    if (child != null) {
                        children.add(child);
                    }
                }
            }
            if (children.isEmpty() && (!thenSpecified || thenItems != null)) {
                diagnostics.add(new ActionDiagnostic(
                        "ACT007", path + ".condition.then",
                        "condition 必须包含非空 then 子管线",
                        "在参数里加 `then: [ ... ]`（else 可选）"));
            }
            if (elseRaw != null) {
                List<Object> elseItems = list(elseRaw);
                if (elseItems == null) {
                    diagnostics.add(new ActionDiagnostic(
                            "ACT003", path + ".condition.else",
                            "else 必须是阶段列表",
                            "写成 `else: [ ... ]`，或者省略 else"));
                } else {
                    for (int index = 0; index < elseItems.size(); index++) {
                        ActionStage child = parseStage(
                                elseItems.get(index),
                                path + ".condition.else[" + index + "]",
                                depth + 1,
                                counter,
                                diagnostics);
                        if (child != null) {
                            elseChildren.add(child);
                        }
                    }
                }
            }
        } else {
            List<Object> childRaw = list(rawChildren);
            if (childRaw != null) {
                for (int index = 0; index < childRaw.size(); index++) {
                    ActionStage child = parseStage(
                            childRaw.get(index),
                            path + ".pipeline[" + index + "]",
                            depth + 1,
                            counter,
                            diagnostics);
                    if (child != null) {
                        children.add(child);
                    }
                }
            }
            if (("repeat".equals(type) || "probability".equals(type)) && children.isEmpty()) {
                diagnostics.add(new ActionDiagnostic(
                        "ACT007", path + ".pipeline",
                        type + " 必须包含非空子管线",
                        "在参数里加 `pipeline: [ ... ]`"));
            }
        }

        StageDescriptor descriptor = catalog.find(type);
        if (descriptor != null) {
            for (String required : descriptor.requiredParameters()) {
                if (isBlank(params.get(required))) {
                    diagnostics.add(new ActionDiagnostic(
                            "ACT002", path + "." + type + "." + required,
                            "缺少必填参数 `" + required + "`",
                            "补上 " + required + " 后重新编译"));
                }
            }
        }

        validateStage(type, params, children, path, diagnostics);
        return new ActionStage(type, params, children, elseChildren, continueOnError);
    }

    private void validateStage(
            String type,
            Map<String, Object> params,
            List<ActionStage> children,
            String path,
            List<ActionDiagnostic> diagnostics) {
        String at = path + "." + type;
        switch (type) {
            case "damage", "heal" -> requireNonNegative(params, "amount", at, diagnostics);
            case "knockback" -> requireNonNegative(params, "strength", at, diagnostics);
            case "particle" -> {
                if (isBlank(params.get("particle")) && isBlank(params.get("preset"))) {
                    diagnostics.add(new ActionDiagnostic("ACT002", at + ".particle",
                            "缺少粒子类型或 preset", "例如 `particle: flame` 或 `preset: flame-ring`"));
                }
            }
            case "sound", "message", "command" -> {
                // 必填检查已覆盖；这里只保证不是空白。
            }
            case "title" -> {
                if (isBlank(params.get("title")) && isBlank(params.get("key"))) {
                    diagnostics.add(new ActionDiagnostic("ACT002", at + ".title",
                            "缺少标题文本或 key", "例如 `title: \"焚天\"`"));
                }
            }
            case "actionbar" -> {
                if (isBlank(params.get("text")) && isBlank(params.get("key"))) {
                    diagnostics.add(new ActionDiagnostic("ACT002", at + ".text",
                            "缺少 ActionBar 文本或 key", "例如 `text: \"完成\"`"));
                }
            }
            case "give-item", "take-item" -> {
                if (isBlank(params.get("material"))) {
                    diagnostics.add(new ActionDiagnostic("ACT002", at + ".material",
                            "缺少物品材质", "例如 `material: minecraft:blaze_rod`"));
                }
            }
            case "spawn-entity", "projectile" -> {
                if (isBlank(params.get("type"))) {
                    diagnostics.add(new ActionDiagnostic("ACT002", at + ".type",
                            "缺少实体类型", "例如 `type: minecraft:small_fireball`"));
                }
            }
            case "ray" -> {
                double range = number(params.get("range"), 0.0D);
                if (range <= 0.0D) {
                    diagnostics.add(new ActionDiagnostic("ACT003", at + ".range",
                            "range 必须大于 0", "例如 `range: 12`"));
                }
            }
            case "area" -> {
                double radius = number(params.get("radius"), 0.0D);
                if (radius <= 0.0D) {
                    diagnostics.add(new ActionDiagnostic("ACT003", at + ".radius",
                            "radius 必须大于 0", "例如 `radius: 3`"));
                }
            }
            case "delay" -> {
                long ticks = parseTicks(params.get("duration"), 0L, at + ".duration", diagnostics);
                if (ticks <= 0L) {
                    diagnostics.add(new ActionDiagnostic("ACT003", at + ".duration",
                            "延迟必须大于 0 tick", "例如 `duration: 1s`"));
                }
            }
            case "repeat" -> {
                int times = (int) number(params.get("times"), 0.0D);
                if (times <= 0 || times > limits.maxLoops()) {
                    diagnostics.add(new ActionDiagnostic("ACT009", at + ".times",
                            "times 必须在 1.." + limits.maxLoops() + " 之间",
                            "调低重复次数或提高 limits.max-loops"));
                }
                long interval = parseTicks(params.get("interval"), 0L, at + ".interval", diagnostics);
                if (interval < 0L) {
                    diagnostics.add(new ActionDiagnostic("ACT009", at + ".interval",
                            "interval 不能为负数", "省略或写 0t 表示同一 tick 内连续执行"));
                }
            }
            case "probability" -> {
                double chance = number(params.get("chance"), -1.0D);
                if (chance < 0.0D || chance > 1.0D) {
                    diagnostics.add(new ActionDiagnostic("ACT010", at + ".chance",
                            "chance 必须在 0..1 之间", "例如 `chance: 0.35`"));
                }
            }
            case "require" -> validateRequire(params, at, diagnostics);
            case "condition" -> validateCondition(params, at, diagnostics);
            case "set-var" -> validateSetVar(params, at, diagnostics);
            case "timeline" -> validateTimeline(params, at, diagnostics);
            default -> {
                // 扩展阶段由目录控制；这里不做额外校验。
            }
        }
        if (!children.isEmpty()
                && !"repeat".equals(type)
                && !"probability".equals(type)
                && !"condition".equals(type)) {
            diagnostics.add(new ActionDiagnostic("ACT012", path,
                    "阶段 `" + type + "` 不接受子管线",
                    "去掉 pipeline，或改用 repeat/probability/condition"));
        }
    }

    private void validateRequire(
            Map<String, Object> params,
            String at,
            List<ActionDiagnostic> diagnostics) {
        Object raw = params.get("condition");
        if (raw == null) {
            return;
        }
        if (!(raw instanceof String) && !(raw instanceof Boolean)) {
            diagnostics.add(new ActionDiagnostic("ACT003", at + ".condition",
                    "condition 必须是字符串表达式或布尔字面量",
                    "例如 `condition: \"health_percent < 0.3\"`"));
            return;
        }
        String condition = String.valueOf(raw).trim();
        if (condition.isEmpty()) {
            return;
        }
        if (requireCondition == null || !requireCondition.available()) {
            diagnostics.add(new ActionDiagnostic("ACT014", at + ".condition",
                    "require 阶段需要启用 script 模块",
                    "在 octant.yml 把 modules.script 设为 true 并重启；可用 /octant doctor 确认模块状态"));
            return;
        }
        String problem = requireCondition.validate(condition);
        if (problem != null) {
            diagnostics.add(new ActionDiagnostic("ACT015", at + ".condition",
                    "条件表达式无效：" + problem,
                    "检查变量名是否在 modules/script.yml 白名单内、函数参数个数与括号是否匹配（见 docs/44）"));
        }
    }

    private void validateCondition(
            Map<String, Object> params,
            String at,
            List<ActionDiagnostic> diagnostics) {
        Object raw = params.get("condition");
        if (raw == null) {
            return;
        }
        if (!(raw instanceof String) && !(raw instanceof Boolean)) {
            diagnostics.add(new ActionDiagnostic("ACT003", at + ".condition",
                    "condition 必须是字符串表达式或布尔字面量",
                    "例如 `condition: \"combo >= 3\"`"));
            return;
        }
        String expression = expressionText(raw);
        if (expression.isEmpty()) {
            return;
        }
        if (requireCondition == null || !requireCondition.available()) {
            diagnostics.add(new ActionDiagnostic("ACT014", at + ".condition",
                    "condition 阶段需要启用 script 模块",
                    "在 octant.yml 把 modules.script 设为 true 并重启；可用 /octant doctor 确认模块状态"));
            return;
        }
        String problem = requireCondition.validate(expression);
        if (problem != null) {
            diagnostics.add(new ActionDiagnostic("ACT015", at + ".condition",
                    "条件表达式无效：" + problem,
                    "检查变量名是否在 modules/script.yml 白名单内、函数参数个数与括号是否匹配（见 docs/45）"));
        }
    }

    private void validateTimeline(
            Map<String, Object> params,
            String at,
            List<ActionDiagnostic> diagnostics) {
        Object bindingsRaw = params.get("bindings");
        if (bindingsRaw != null) {
            if (!(bindingsRaw instanceof Map<?, ?> bindings)) {
                diagnostics.add(new ActionDiagnostic("ACT003", at + ".bindings",
                        "bindings 必须是「预设参数: 轨道名」映射",
                        "例如 `bindings: { radius: radius }`"));
            } else {
                for (Map.Entry<?, ?> entry : bindings.entrySet()) {
                    String rawKey = String.valueOf(entry.getKey());
                    String key = rawKey.trim().toLowerCase(Locale.ROOT);
                    String entryPath = at + ".bindings." + (key.isEmpty() ? rawKey : key);
                    if (key.isEmpty() || !key.matches("[a-z][a-z0-9_-]{0,63}")) {
                        diagnostics.add(new ActionDiagnostic("ACT003", entryPath,
                                "bindings 的预设参数名必须是以字母开头的 snake/kebab 名称",
                                "例如 `radius: radius` 或 `y-offset: y`"));
                        continue;
                    }
                    Object rawTrack = entry.getValue();
                    if (!(rawTrack instanceof CharSequence text) || text.toString().isBlank()) {
                        diagnostics.add(new ActionDiagnostic("ACT003", entryPath,
                                "轨道名必须是非空字符串",
                                "例如 `radius: radius`"));
                    }
                }
            }
        }
        if (params.containsKey("every")) {
            Object everyRaw = params.get("every");
            double every = everyRaw instanceof Number number
                    ? number.doubleValue()
                    : Double.NaN;
            if (!Double.isFinite(every)
                    || every != Math.rint(every)
                    || every < 1.0D
                    || every > 72000.0D) {
                diagnostics.add(new ActionDiagnostic("ACT003", at + ".every",
                        "every 必须是 1..72000 的整数 tick",
                        "例如 `every: 2` 表示从 tick 0 起每 2 tick 触发一次"));
            }
        }
        validateTimelineSounds(params, at, diagnostics);
    }

    private void validateTimelineSounds(
            Map<String, Object> params,
            String at,
            List<ActionDiagnostic> diagnostics) {
        if (!params.containsKey("sounds")) {
            return;
        }
        String base = at + ".sounds";
        Object raw = params.get("sounds");
        if (!(raw instanceof List<?> list)) {
            diagnostics.add(new ActionDiagnostic("ACT003", base,
                    "sounds 必须是音效提示列表",
                    "例如 `sounds: [{ at: 0, key: entity.blaze.shoot, volume: 1.0, pitch: 0.8 }]`"));
            return;
        }
        java.util.Set<String> allowed = java.util.Set.of("at", "key", "volume", "pitch");
        for (int index = 0; index < list.size(); index++) {
            Object item = list.get(index);
            String cuePath = base + "[" + index + "]";
            if (!(item instanceof Map<?, ?> cue)) {
                diagnostics.add(new ActionDiagnostic("ACT003", cuePath,
                        "音效提示必须是映射",
                        "每项包含必填 `at`（tick）与 `key`，可选 `volume` 0..10、`pitch` 0.5..2"));
                continue;
            }
            for (Object rawKey : cue.keySet()) {
                String field = String.valueOf(rawKey);
                if (!allowed.contains(field)) {
                    diagnostics.add(new ActionDiagnostic("ACT003", cuePath + "." + field,
                            "音效提示包含未知字段：" + field,
                            "允许的字段：at、key、volume、pitch"));
                }
            }
            if (!cue.containsKey("key")) {
                diagnostics.add(new ActionDiagnostic("ACT002", cuePath + ".key",
                        "音效提示缺少 key",
                        "例如 `key: entity.blaze.shoot`"));
            } else {
                Object keyRaw = cue.get("key");
                if (!(keyRaw instanceof CharSequence keyText) || keyText.toString().isBlank()) {
                    diagnostics.add(new ActionDiagnostic("ACT003", cuePath + ".key",
                            "音效 key 必须是非空字符串",
                            "例如 `key: entity.blaze.shoot`"));
                }
            }
            if (!cue.containsKey("at")) {
                diagnostics.add(new ActionDiagnostic("ACT002", cuePath + ".at",
                        "音效提示缺少 at",
                        "例如 `at: 0` 表示时间线 tick 0 触发；at 必须是 0..72000 的整数"));
            } else {
                Object atRaw = cue.get("at");
                double tick = atRaw instanceof Number number ? number.doubleValue() : Double.NaN;
                if (!Double.isFinite(tick)
                        || tick != Math.rint(tick)
                        || tick < 0.0D
                        || tick > 72000.0D) {
                    diagnostics.add(new ActionDiagnostic("ACT003", cuePath + ".at",
                            "at 必须是 0..72000 的整数 tick",
                            "at 不能超过时间线时长，且独立于 every 节流触发"));
                }
            }
            validateTimelineSoundNumber(cue, "volume", 0.0D, 10.0D, cuePath, diagnostics);
            validateTimelineSoundNumber(cue, "pitch", 0.5D, 2.0D, cuePath, diagnostics);
        }
    }

    private void validateTimelineSoundNumber(
            Map<?, ?> cue,
            String field,
            double min,
            double max,
            String cuePath,
            List<ActionDiagnostic> diagnostics) {
        if (!cue.containsKey(field)) {
            return;
        }
        Object raw = cue.get(field);
        double value = raw instanceof Number number ? number.doubleValue() : Double.NaN;
        if (!Double.isFinite(value) || value < min || value > max) {
            diagnostics.add(new ActionDiagnostic("ACT003", cuePath + "." + field,
                    field + " 必须是 " + min + ".." + max + " 的数值",
                    "补充可省略，省略时 volume=1.0、pitch=1.0"));
        }
    }

    private void validateSetVar(
            Map<String, Object> params,
            String at,
            List<ActionDiagnostic> diagnostics) {
        Object rawName = params.get("name");
        String name = null;
        if (rawName != null) {
            if (!(rawName instanceof String)) {
                diagnostics.add(new ActionDiagnostic("ACT003", at + ".name",
                        "name 必须是变量名字符串",
                        "例如 `name: combo`"));
            } else {
                name = ((String) rawName).trim();
            }
        }
        Object rawValue = params.get("value");
        String expression = null;
        if (rawValue != null) {
            if (rawValue instanceof String || rawValue instanceof Number || rawValue instanceof Boolean) {
                expression = expressionText(rawValue);
            } else {
                diagnostics.add(new ActionDiagnostic("ACT003", at + ".value",
                        "value 必须是表达式字符串或数值/布尔字面量",
                        "例如 `value: \"combo + 1\"`、`value: 1` 或 `value: true`"));
            }
        }
        boolean hasName = name != null && !name.isEmpty();
        boolean hasExpression = expression != null && !expression.isEmpty();
        if (!hasName && !hasExpression) {
            return;
        }
        if (requireCondition == null || !requireCondition.available()) {
            diagnostics.add(new ActionDiagnostic("ACT014", at,
                    "set-var 阶段需要启用 script 模块",
                    "在 octant.yml 把 modules.script 设为 true 并重启；可用 /octant doctor 确认模块状态"));
            return;
        }
        if (hasName) {
            String problem = requireCondition.validateWriteTarget(name);
            if (problem != null) {
                diagnostics.add(new ActionDiagnostic("ACT016", at + ".name",
                        "set-var 目标变量不可写：" + name + "（" + problem + "）",
                        "目标必须在 modules/script.yml 的 variables.whitelist 内，且不能是只读内置变量；"
                                + "默认可写组合变量 combo，或添加自定义白名单变量"));
            }
        }
        if (hasExpression) {
            String problem = requireCondition.validate(expression);
            if (problem != null) {
                diagnostics.add(new ActionDiagnostic("ACT015", at + ".value",
                        "表达式无效：" + problem,
                        "检查变量名是否在 modules/script.yml 白名单内、函数参数个数与括号是否匹配（见 docs/45）"));
            }
        }
    }

    private static String expressionText(Object raw) {
        if (raw instanceof Boolean bool) {
            return bool.toString();
        }
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                return "";
            }
            return ActionVariables.format(value);
        }
        return String.valueOf(raw).trim();
    }

    private void requireNonNegative(
            Map<String, Object> params,
            String key,
            String at,
            List<ActionDiagnostic> diagnostics) {
        if (!params.containsKey(key)) {
            return;
        }
        if (number(params.get(key), -1.0D) < 0.0D) {
            diagnostics.add(new ActionDiagnostic("ACT003", at + "." + key,
                    key + " 不能为负数", "改成 >= 0 的数值"));
        }
    }

    private TriggerSpec parseTrigger(Object raw, List<ActionDiagnostic> diagnostics) {
        String type = "none";
        String item = "";
        boolean sneak = false;
        long interval = 0L;
        if (raw instanceof String text && !text.isBlank()) {
            type = text.trim().toLowerCase(Locale.ROOT);
        } else if (raw instanceof Map<?, ?>) {
            Map<String, Object> trigger = map(raw);
            Object typeValue = trigger.get("type");
            if (typeValue != null) {
                type = ActionTriggerTypes.canonical(String.valueOf(typeValue));
            }
            Object itemValue = trigger.get("item");
            item = itemValue == null ? "" : String.valueOf(itemValue).trim();
            sneak = bool(trigger.get("sneak"), false);
            interval = parseTicks(trigger.get("interval"), 0L, "trigger.interval", diagnostics);
        }
        if ("timer".equals(type) && interval <= 0L) {
            diagnostics.add(new ActionDiagnostic("ACT013", "trigger.interval",
                    "timer 触发器必须配置正数 interval", "例如 `interval: 2s`"));
        }
        return new TriggerSpec(type, item, sneak, interval);
    }

    private ActionTarget parseTarget(Object raw, List<ActionDiagnostic> diagnostics) {
        if (raw == null) {
            return ActionTarget.self();
        }
        if (raw instanceof String text) {
            return validateTarget(text, 8.0D, 3.0D, 0, false, true, "caster", diagnostics);
        }
        if (!(raw instanceof Map<?, ?>)) {
            diagnostics.add(new ActionDiagnostic("ACT006", "target",
                    "target 必须是字符串或映射", "例如 `target: {type: nearby, range: 8}`"));
            return ActionTarget.self();
        }
        Map<String, Object> target = map(raw);
        String type = target.get("type") == null ? "self" : String.valueOf(target.get("type"));
        double range = number(target.get("range"), 8.0D);
        double radius = number(target.get("radius"), 3.0D);
        int maxTargets = (int) number(target.get("max-targets"), limits.maxTargets());
        boolean throughWall = bool(target.get("through-wall"), false);
        boolean allowEmpty = bool(target.get("allow-empty"), "self".equalsIgnoreCase(type));
        String center = target.get("center") == null ? "caster" : String.valueOf(target.get("center"));
        return validateTarget(type, range, radius, maxTargets, throughWall, allowEmpty, center, diagnostics);
    }

    private ActionTarget validateTarget(
            String type,
            double range,
            double radius,
            int maxTargets,
            boolean throughWall,
            boolean allowEmpty,
            String center,
            List<ActionDiagnostic> diagnostics) {
        String normalized = type.trim().toLowerCase(Locale.ROOT);
        if (!List.of("self", "nearby", "ray", "area", "party", "marker").contains(normalized)) {
            diagnostics.add(new ActionDiagnostic("ACT006", "target.type",
                    "未知目标类型 `" + type + "`",
                    "内置类型：self / nearby / ray / area / party / marker"));
        }
        return new ActionTarget(normalized, range, radius, maxTargets, throughWall, allowEmpty, center);
    }

    private long parseTicks(Object raw, long fallback, String path, List<ActionDiagnostic> diagnostics) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return Math.max(0L, Math.round(number.doubleValue()));
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            if (text.endsWith("ms")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 2)) / 50.0D));
            }
            if (text.endsWith("t")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1))));
            }
            if (text.endsWith("s")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 20.0D));
            }
            if (text.endsWith("m")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 1200.0D));
            }
            return Math.max(0L, Math.round(Double.parseDouble(text)));
        } catch (NumberFormatException ignored) {
            diagnostics.add(new ActionDiagnostic("ACT003", path,
                    "无法解析时间 `" + raw + "`", "用 tick 数或 1s / 500ms / 2t 形式"));
            return fallback;
        }
    }

    private static boolean isBlank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text);
        }
        return fallback;
    }

    private static double number(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static Map<String, Object> map(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!(value instanceof Map<?, ?> source)) {
            return result;
        }
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private static List<Object> list(Object value) {
        if (!(value instanceof List<?> source)) {
            return null;
        }
        return new ArrayList<>(source);
    }

    private record TriggerSpec(String type, String item, boolean sneak, long intervalTicks) {
    }

    private record CompileResult(ActionLine line, List<ActionDiagnostic> diagnostics) {
    }

    private static final class Counter {
        private int value;
    }
}
