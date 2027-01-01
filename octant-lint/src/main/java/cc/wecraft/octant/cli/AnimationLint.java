package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 离线校验 animations/*.yml：严格 schema（未知键即错误）、关键帧顺序/范围/时长、
 * 全局 ID 唯一性，与运行时 AnimationYamlLoader / AnimationDefinition / AnimationTrack
 * 保持同一口径，但一次收集全部问题并附带文件、键路径与行号。
 */
final class AnimationLint {

    private static final Set<String> TOP_KEYS = Set.of("schema-version", "module", "animations");
    private static final Set<String> ANIMATION_KEYS = Set.of("duration-ticks", "loop", "priority", "tracks");
    private static final Set<String> KEYFRAME_KEYS = Set.of("tick", "value", "easing");

    private AnimationLint() {
    }

    record Result(int filesScanned, Map<String, AnimationDefinition> animations, List<LintIssue> issues) {
    }

    static Result load(Path root, LoadedConfigs configs) {
        Path directory = root.resolve("animations");
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(directory)) {
            try (var stream = Files.list(directory)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".yml"))
                        .sorted()
                        .forEach(files::add);
            } catch (IOException error) {
                List<LintIssue> issues = List.of(LintIssue.error("LINT_YAML", "animations", "", 0,
                        "无法读取 animations 目录：" + error.getMessage()));
                return new Result(0, Map.of(), issues);
            }
        }
        List<LintIssue> issues = new ArrayList<>();
        Map<String, AnimationDefinition> definitions = new LinkedHashMap<>();
        Map<String, String> definedAt = new LinkedHashMap<>();
        AnimationLimits limits = configs.animationSettings().limits();
        for (Path file : files) {
            String rel = "animations/" + file.getFileName();
            lintFile(file, rel, limits, definitions, definedAt, issues);
        }
        return new Result(files.size(), definitions, List.copyOf(issues));
    }

    private static void lintFile(Path file, String rel, AnimationLimits limits,
                                 Map<String, AnimationDefinition> definitions,
                                 Map<String, String> definedAt, List<LintIssue> issues) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return;
        }
        Map<String, Object> root = doc.root();
        for (String key : root.keySet()) {
            if (!TOP_KEYS.contains(key)) {
                issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, key, doc.lineOf(key),
                        "未知顶层键 `" + key + "`", "允许的键：schema-version, module, animations"));
            }
        }
        Object schemaVersion = root.get("schema-version");
        if (schemaVersion == null) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "schema-version", 1,
                    "缺少 schema-version", "补充 schema-version: 1"));
        } else if (!(schemaVersion instanceof Number number) || number.doubleValue() != 1.0D
                || !Double.isFinite(number.doubleValue())) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "schema-version", doc.lineOf("schema-version"),
                    "schema-version 必须为 1，实际为 " + ConfigLint.describe(schemaVersion)));
        }
        Object module = root.get("module");
        if (module == null) {
            issues.add(LintIssue.warning("LINT_HEADER", rel, "module", 1,
                    "缺少 module 字段（运行时按 animation 处理，建议显式写出）"));
        } else if (!"animation".equals(String.valueOf(module))) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "module", doc.lineOf("module"),
                    "module 必须为 `animation`，实际为 " + ConfigLint.describe(module)));
        }
        Object animationsRaw = root.get("animations");
        if (animationsRaw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, "animations", 1,
                    "缺少 animations 映射", "在 animations 下声明至少一条时间线"));
            return;
        }
        if (!(animationsRaw instanceof Map<?, ?> animations)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, "animations", doc.lineOf("animations"),
                    "animations 必须是映射（时间线 ID: 定义）"));
            return;
        }
        for (Map.Entry<?, ?> entry : animations.entrySet()) {
            lintAnimation(doc, rel, String.valueOf(entry.getKey()), entry.getValue(),
                    limits, definitions, definedAt, issues);
        }
    }

    private static void lintAnimation(YamlDocument doc, String rel, String rawKey, Object rawValue,
                                      AnimationLimits limits, Map<String, AnimationDefinition> definitions,
                                      Map<String, String> definedAt, List<LintIssue> issues) {
        String basePath = "animations." + rawKey;
        int baseLine = doc.lineOf(basePath);
        String id = canonicalAnimationId(rawKey);
        if (!AnimationDefinition.isValidId(id)) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, basePath, baseLine,
                    "时间线 ID 非法：`" + rawKey + "`",
                    "格式 <namespace>:<path>（短名会自动补 octant:），path 只允许小写字母/数字/下划线/短横线"));
            return;
        }
        String previous = definedAt.putIfAbsent(id, rel + ":" + baseLine);
        if (previous != null) {
            issues.add(LintIssue.error("LINT_DUPLICATE_ID", rel, basePath, baseLine,
                    "时间线 ID `" + id + "` 重复（首次定义在 " + previous + "）",
                    "保留唯一 ID，或重命名本时间线"));
            return;
        }
        if (!(rawValue instanceof Map<?, ?> mapRaw)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, basePath, baseLine,
                    "时间线定义必须是映射（duration-ticks/loop/priority/tracks）"));
            return;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (Map.Entry<?, ?> item : mapRaw.entrySet()) {
            map.put(String.valueOf(item.getKey()), item.getValue());
        }
        for (String key : map.keySet()) {
            if (!ANIMATION_KEYS.contains(key)) {
                issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, basePath + "." + key,
                        doc.lineOf(basePath + "." + key),
                        "未知时间线键 `" + key + "`（运行时严格拒绝）",
                        "允许的键：duration-ticks, loop, priority, tracks"));
            }
        }
        boolean ok = true;
        long duration = 0L;
        Object durationRaw = map.get("duration-ticks");
        String durationPath = basePath + ".duration-ticks";
        if (durationRaw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, durationPath, baseLine,
                    "缺少必填项 duration-ticks"));
            ok = false;
        } else if (!(durationRaw instanceof Number number) || !isIntegral(number)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, durationPath, doc.lineOf(durationPath),
                    "duration-ticks 必须是整数，实际为 " + ConfigLint.describe(durationRaw)));
            ok = false;
        } else {
            duration = number.longValue();
            if (duration <= 0L) {
                issues.add(LintIssue.error("LINT_RANGE", rel, durationPath, doc.lineOf(durationPath),
                        "duration-ticks 必须 > 0，实际为 " + duration));
                ok = false;
            } else if (duration > limits.maxDurationTicks()) {
                issues.add(LintIssue.error("LINT_RANGE", rel, durationPath, doc.lineOf(durationPath),
                        "duration-ticks=" + duration + " 超过模块上限 " + limits.maxDurationTicks(),
                        "缩短时长，或提高 modules/animation.yml 的 limits.max-duration-ticks"));
                ok = false;
            }
        }
        boolean loop = false;
        Object loopRaw = map.get("loop");
        if (loopRaw != null) {
            if (loopRaw instanceof Boolean bool) {
                loop = bool;
            } else {
                issues.add(LintIssue.error("LINT_TYPE", rel, basePath + ".loop",
                        doc.lineOf(basePath + ".loop"),
                        "loop 必须是 true/false，实际为 " + ConfigLint.describe(loopRaw)));
                ok = false;
            }
        }
        int priority = 0;
        Object priorityRaw = map.get("priority");
        if (priorityRaw != null) {
            if (!(priorityRaw instanceof Number number) || !isIntegral(number)
                    || number.longValue() < Integer.MIN_VALUE || number.longValue() > Integer.MAX_VALUE) {
                issues.add(LintIssue.error("LINT_TYPE", rel, basePath + ".priority",
                        doc.lineOf(basePath + ".priority"),
                        "priority 必须是 32 位整数，实际为 " + ConfigLint.describe(priorityRaw)));
                ok = false;
            } else {
                priority = (int) number.longValue();
            }
        }
        Object tracksRaw = map.get("tracks");
        String tracksPath = basePath + ".tracks";
        if (tracksRaw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, tracksPath, baseLine,
                    "缺少必填项 tracks"));
            return;
        }
        if (!(tracksRaw instanceof Map<?, ?> tracksMap)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, tracksPath, doc.lineOf(tracksPath),
                    "tracks 必须是映射（轨道名: 关键帧列表）"));
            return;
        }
        if (tracksMap.isEmpty()) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, tracksPath, doc.lineOf(tracksPath),
                    "tracks 至少需要一条轨道"));
            return;
        }
        if (tracksMap.size() > limits.maxTracks()) {
            issues.add(LintIssue.error("LINT_RANGE", rel, tracksPath, doc.lineOf(tracksPath),
                    "轨道数 " + tracksMap.size() + " 超过模块上限 " + limits.maxTracks()));
            ok = false;
        }
        List<AnimationTrack> tracks = new ArrayList<>();
        boolean durationKnown = duration > 0L;
        for (Map.Entry<?, ?> trackEntry : tracksMap.entrySet()) {
            String trackName = String.valueOf(trackEntry.getKey());
            String trackPath = tracksPath + "." + trackName;
            Object framesRaw = trackEntry.getValue();
            if (!(framesRaw instanceof List<?> frames)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, trackPath, doc.lineOf(trackPath),
                        "轨道 `" + trackName + "` 必须是关键帧列表"));
                ok = false;
                continue;
            }
            if (frames.isEmpty()) {
                issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, trackPath, doc.lineOf(trackPath),
                        "轨道 `" + trackName + "` 至少需要一个关键帧"));
                ok = false;
                continue;
            }
            if (frames.size() > limits.maxKeyframesPerTrack()) {
                issues.add(LintIssue.error("LINT_RANGE", rel, trackPath, doc.lineOf(trackPath),
                        "关键帧数 " + frames.size() + " 超过模块上限 " + limits.maxKeyframesPerTrack()));
                ok = false;
            }
            List<AnimationKeyframe> keyframes = new ArrayList<>();
            boolean trackOk = true;
            long previousTick = -1L;
            for (int index = 0; index < frames.size(); index++) {
                String framePath = trackPath + "[" + index + "]";
                Object frameRaw = frames.get(index);
                int frameLine = doc.lineOf(framePath);
                if (!(frameRaw instanceof Map<?, ?> frameMapRaw)) {
                    issues.add(LintIssue.error("LINT_TYPE", rel, framePath, frameLine,
                            "关键帧必须是映射（tick/value/easing）"));
                    trackOk = false;
                    continue;
                }
                Map<String, Object> frameMap = new LinkedHashMap<>();
                for (Map.Entry<?, ?> item : frameMapRaw.entrySet()) {
                    frameMap.put(String.valueOf(item.getKey()), item.getValue());
                }
                for (String key : frameMap.keySet()) {
                    if (!KEYFRAME_KEYS.contains(key)) {
                        issues.add(LintIssue.error("LINT_UNKNOWN_KEY", rel, framePath + "." + key,
                                doc.lineOf(framePath + "." + key),
                                "未知关键帧键 `" + key + "`（运行时严格拒绝）",
                                "允许的键：tick, value, easing"));
                        trackOk = false;
                    }
                }
                Object tickRaw = frameMap.get("tick");
                long tick = -1L;
                if (tickRaw == null) {
                    issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, framePath + ".tick", frameLine,
                            "缺少必填项 tick"));
                    trackOk = false;
                } else if (!(tickRaw instanceof Number number) || !isIntegral(number)) {
                    issues.add(LintIssue.error("LINT_TYPE", rel, framePath + ".tick",
                            doc.lineOf(framePath + ".tick"),
                            "tick 必须是整数，实际为 " + ConfigLint.describe(tickRaw)));
                    trackOk = false;
                } else {
                    tick = number.longValue();
                    if (tick < 0L) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, framePath + ".tick",
                                doc.lineOf(framePath + ".tick"), "tick 不能为负数：" + tick));
                        trackOk = false;
                    } else if (tick <= previousTick) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, framePath + ".tick",
                                doc.lineOf(framePath + ".tick"),
                                "关键帧 tick 必须严格递增：当前 " + tick + " 不大于前一帧 " + previousTick));
                        trackOk = false;
                    } else if (durationKnown && tick > duration) {
                        issues.add(LintIssue.error("LINT_RANGE", rel, framePath + ".tick",
                                doc.lineOf(framePath + ".tick"),
                                "关键帧 tick=" + tick + " 超过时间线时长 " + duration));
                        trackOk = false;
                    }
                    previousTick = Math.max(previousTick, tick);
                }
                Object valueRaw = frameMap.get("value");
                double value = 0.0D;
                if (valueRaw == null) {
                    issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, framePath + ".value", frameLine,
                            "缺少必填项 value"));
                    trackOk = false;
                } else if (!(valueRaw instanceof Number number)) {
                    issues.add(LintIssue.error("LINT_TYPE", rel, framePath + ".value",
                            doc.lineOf(framePath + ".value"),
                            "value 必须是数字，实际为 " + ConfigLint.describe(valueRaw)));
                    trackOk = false;
                } else if (!Double.isFinite(number.doubleValue())) {
                    issues.add(LintIssue.error("LINT_RANGE", rel, framePath + ".value",
                            doc.lineOf(framePath + ".value"), "value 必须是有限数字"));
                    trackOk = false;
                } else {
                    value = number.doubleValue();
                }
                Easing easing = Easing.LINEAR;
                Object easingRaw = frameMap.get("easing");
                if (easingRaw != null) {
                    if (!(easingRaw instanceof String text)) {
                        issues.add(LintIssue.error("LINT_TYPE", rel, framePath + ".easing",
                                doc.lineOf(framePath + ".easing"),
                                "easing 必须是字符串，实际为 " + ConfigLint.describe(easingRaw)));
                        trackOk = false;
                    } else {
                        try {
                            easing = Easing.parse(text);
                        } catch (IllegalArgumentException error) {
                            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, framePath + ".easing",
                                    doc.lineOf(framePath + ".easing"), error.getMessage(),
                                    "可用：linear / step / ease-in / ease-out / ease-in-out"));
                            trackOk = false;
                        }
                    }
                }
                if (trackOk) {
                    keyframes.add(new AnimationKeyframe(tick, value, easing));
                }
            }
            if (!trackOk) {
                ok = false;
                continue;
            }
            try {
                tracks.add(new AnimationTrack(trackName, keyframes));
            } catch (IllegalArgumentException error) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, trackPath, doc.lineOf(trackPath),
                        "轨道定义非法：" + error.getMessage()));
                ok = false;
            }
        }
        if (!ok) {
            return;
        }
        try {
            definitions.put(id, new AnimationDefinition(id, duration, loop, priority, tracks));
        } catch (IllegalArgumentException error) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, basePath, baseLine,
                    "时间线定义非法：" + error.getMessage()));
        }
    }

    private static String canonicalAnimationId(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return value.isEmpty() || value.indexOf(':') >= 0 ? value : "octant:" + value;
    }

    private static boolean isIntegral(Number number) {
        double value = number.doubleValue();
        return Double.isFinite(value) && value == Math.rint(value);
    }
}
