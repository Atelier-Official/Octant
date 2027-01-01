package cc.wecraft.octant.bench;

import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationSample;
import cc.wecraft.octant.api.animation.ParticleShape;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;
import cc.wecraft.octant.api.craft.CraftQuote;
import cc.wecraft.octant.api.craft.Recipe;
import cc.wecraft.octant.api.craft.UnlockService;
import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.cli.CliBenchSupport;
import cc.wecraft.octant.cli.OctantLint;
import cc.wecraft.octant.cli.OfflineWorkspace;
import cc.wecraft.octant.cli.simulate.SimulationEngine;
import cc.wecraft.octant.cli.simulate.SimulationRequest;
import cc.wecraft.octant.cli.simulate.SimulationResult;
import cc.wecraft.octant.internal.action.ActionCompilerSupport;
import cc.wecraft.octant.internal.action.ActionLimits;
import cc.wecraft.octant.internal.action.StageCatalog;
import cc.wecraft.octant.internal.animation.AnimationConflictPolicy;
import cc.wecraft.octant.internal.animation.SimpleAnimationService;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;
import cc.wecraft.octant.internal.craft.SimpleRecipeBook;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.stat.SimpleStatService;
import cc.wecraft.octant.internal.stat.StatCodecBenchSupport;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * 11 个固定基准用例：每项都调用生产纯逻辑实现（或离线工具同一入口），
 * 准备阶段校验夹具与语义，计时区间只跑被测操作。
 */
final class BenchCases {

    private BenchCases() {
    }

    static List<BenchCase> all() {
        return List.of(
                new ConfigLoadCase(),
                new LintCliCase(),
                new SimulateCliCase(),
                new ActionCompileCase(),
                new SkillPipelineCase(),
                new AnimationEvaluateCase(),
                new ParticleResolveCase(),
                new DataCodecCase(),
                new DataCacheCase(),
                new CraftQuoteCase(),
                new CraftFilterCase());
    }

    // ---------------------------------------------------------------- 1. config-load

    private static final class ConfigLoadCase implements BenchCase {
        @Override
        public String name() {
            return "config-load";
        }

        @Override
        public String description() {
            return "lint 同源配置解析（octant.yml + modules/{action,script,animation}.yml）";
        }

        @Override
        public Workload setup(Path root) {
            CliBenchSupport.ConfigLoadSnapshot probe = CliBenchSupport.loadConfigs(root, root.toString());
            require(probe.filesScanned() == 4, "clean 夹具应扫描 4 个配置文件，实际 " + probe.filesScanned());
            require(probe.issues() == 0, "clean 配置不应产生问题，实际 " + probe.issues());
            require(probe.presetsDeclared() == 2, "clean 配置应声明 2 个自定义预设，实际 " + probe.presetsDeclared());
            long expectedChecksum = checksum(probe);
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("config.filesScanned", probe.filesScanned());
                    checks.put("config.issues", probe.issues());
                    checks.put("config.presetsDeclared", probe.presetsDeclared());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        CliBenchSupport.ConfigLoadSnapshot snapshot =
                                CliBenchSupport.loadConfigs(root, root.toString());
                        require(checksum(snapshot) == expectedChecksum, "配置加载结果不一致");
                    }
                    // 校验和是单次语义指纹，不随批大小变化；否则跨轮/跨端比较会误报。
                    return expectedChecksum;
                }
            };
        }

        private static long checksum(CliBenchSupport.ConfigLoadSnapshot snapshot) {
            return snapshot.filesScanned() * 1_000L + snapshot.issues() * 100L
                    + snapshot.presetsDeclared() * 10L + 1L;
        }
    }

    // ---------------------------------------------------------------- 2. lint

    private static final class LintCliCase implements BenchCase {
        private static final String DISPLAY_ROOT = "examples/lint/clean";

        @Override
        public String name() {
            return "lint";
        }

        @Override
        public String description() {
            return "octant-lint lint --strict --json 端到端 CLI（clean 夹具）";
        }

        @Override
        public Workload setup(Path root) {
            OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, DISPLAY_ROOT);
            require(analysis.report().filesScanned() == 7, "clean lint 应扫描 7 个文件，实际 "
                    + analysis.report().filesScanned());
            require(analysis.report().skillsLoaded() == 3, "clean lint 应加载 3 个技能，实际 "
                    + analysis.report().skillsLoaded());
            require(analysis.report().animationsLoaded() == 2, "clean lint 应加载 2 条时间线，实际 "
                    + analysis.report().animationsLoaded());
            require(analysis.report().presetCount() == 7, "clean lint 应合并 7 个预设，实际 "
                    + analysis.report().presetCount());
            require(analysis.report().errorCount() == 0 && analysis.report().warningCount() == 0,
                    "clean lint 必须零错误零告警");
            require(analysis.report().ok(true), "strict 模式下 clean lint 必须通过");
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("lint.files", analysis.report().filesScanned());
                    checks.put("lint.skills", analysis.report().skillsLoaded());
                    checks.put("lint.animations", analysis.report().animationsLoaded());
                    checks.put("lint.presets", analysis.report().presetCount());
                    checks.put("lint.errors", analysis.report().errorCount());
                    checks.put("lint.warnings", analysis.report().warningCount());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    long outputBytes = -1L;
                    for (int index = 0; index < iterations; index++) {
                        ByteArrayOutputStream stdout = new ByteArrayOutputStream(1024);
                        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
                        PrintStream out = new PrintStream(stdout, false, StandardCharsets.UTF_8);
                        PrintStream err = new PrintStream(stderr, false, StandardCharsets.UTF_8);
                        int code = OctantLint.run(new String[]{
                                "lint", "--root", root.toString(), "--strict", "--json"}, out, err);
                        out.flush();
                        err.flush();
                        require(code == 0, "lint CLI 退出码 " + code + "：" + stderr.toString(StandardCharsets.UTF_8));
                        require(stderr.size() == 0, "lint CLI 不应输出 stderr：" + stderr.toString(StandardCharsets.UTF_8));
                        String json = stdout.toString(StandardCharsets.UTF_8);
                        require(json.contains("\"ok\": true") && json.contains("\"errors\": 0"),
                                "lint CLI JSON 缺少通过标记：" + json);
                        require(stdout.size() > 0, "lint CLI 未产生输出");
                        if (outputBytes < 0L) {
                            outputBytes = stdout.size();
                        } else {
                            require(stdout.size() == outputBytes, "lint CLI 输出字节数应可重复");
                        }
                    }
                    return outputBytes;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 3. simulate

    private static final class SimulateCliCase implements BenchCase {
        private static final String DISPLAY_ROOT = "examples/lint/clean";

        @Override
        public String name() {
            return "simulate";
        }

        @Override
        public String description() {
            return "octant-lint simulate clean/storm + 时间线采样 --json 端到端 CLI";
        }

        @Override
        public Workload setup(Path root) {
            Probe probe = probe(root);
            Map<String, Object> checks = new LinkedHashMap<>();
            checks.put("simulate.success", true);
            checks.put("simulate.hits", probe.hits());
            checks.put("simulate.damage", probe.damage());
            checks.put("simulate.energyCost", probe.energyCost());
            checks.put("simulate.cooldownTicks", probe.cooldownTicks());
            checks.put("simulate.animationSamples", probe.animationSamples());
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    long outputBytes = -1L;
                    for (int index = 0; index < iterations; index++) {
                        long current = runCli(root);
                        require(current > 0L, "simulate CLI 未产生输出");
                        if (outputBytes < 0L) {
                            outputBytes = current;
                        } else {
                            require(current == outputBytes, "simulate CLI 输出字节数应可重复");
                        }
                    }
                    return outputBytes;
                }
            };
        }

        private static long runCli(Path root) {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream(2048);
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            PrintStream out = new PrintStream(stdout, false, StandardCharsets.UTF_8);
            PrintStream err = new PrintStream(stderr, false, StandardCharsets.UTF_8);
            int code = OctantLint.run(new String[]{
                    "simulate", "--root", root.toString(), "--skill", "clean/storm",
                    "--animation", "octant:ember_cast", "--animation-step", "2", "--json"}, out, err);
            out.flush();
            err.flush();
            require(code == 0, "simulate CLI 退出码 " + code + "：" + stderr.toString(StandardCharsets.UTF_8));
            require(stderr.size() == 0, "simulate CLI 不应输出 stderr");
            return stdout.size();
        }

        private static Probe probe(Path root) {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream(4096);
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            PrintStream out = new PrintStream(stdout, false, StandardCharsets.UTF_8);
            PrintStream err = new PrintStream(stderr, false, StandardCharsets.UTF_8);
            int code = OctantLint.run(new String[]{
                    "simulate", "--root", root.toString(), "--skill", "clean/storm",
                    "--animation", "octant:ember_cast", "--animation-step", "2", "--json"}, out, err);
            out.flush();
            err.flush();
            require(code == 0, "simulate 探针退出码 " + code + "：" + stderr.toString(StandardCharsets.UTF_8));
            Object loaded = new Yaml().load(stdout.toString(StandardCharsets.UTF_8));
            require(loaded instanceof Map<?, ?>, "simulate JSON 顶层应为对象");
            @SuppressWarnings("unchecked")
            Map<String, Object> json = (Map<String, Object>) loaded;
            require("clean/storm".equals(json.get("skill")), "skill 字段不符：" + json.get("skill"));
            require(Boolean.TRUE.equals(json.get("success")), "storm 模拟必须成功：" + json.get("failure"));
            require("NONE".equals(json.get("failure")), "failure 应为 NONE：" + json.get("failure"));
            int hits = number(json.get("hits")).intValue();
            double damage = number(json.get("damageDealt")).doubleValue();
            double energyCost = number(json.get("energyCost")).doubleValue();
            int cooldownTicks = number(json.get("cooldownTicks")).intValue();
            require(hits == 1, "storm 命中次数应为 1，实际 " + hits);
            require(damage == 6.0D, "storm 伤害应为 6.0，实际 " + damage);
            require(energyCost == 30.0D, "storm 能量消耗应为 30.0，实际 " + energyCost);
            require(cooldownTicks == 60, "storm 冷却应为 60 tick，实际 " + cooldownTicks);
            require(Boolean.FALSE.equals(json.get("truncated")), "storm 模拟不应被截断");
            require(json.get("animations") instanceof Map<?, ?>, "simulate JSON 缺少 animations");
            Map<?, ?> animations = (Map<?, ?>) json.get("animations");
            Object cast = animations.get("octant:ember_cast");
            require(cast instanceof Map<?, ?>, "animations 缺少 octant:ember_cast");
            Object samples = ((Map<?, ?>) cast).get("samples");
            require(samples instanceof List<?>, "时间线采样缺少 samples 列表");
            int sampleCount = ((List<?>) samples).size();
            require(sampleCount == 13, "24 tick / step 2 应产生 13 个采样点，实际 " + sampleCount);
            return new Probe(hits, damage, energyCost, cooldownTicks, sampleCount);
        }

        private record Probe(int hits, double damage, double energyCost, int cooldownTicks, int animationSamples) {
        }
    }

    // ---------------------------------------------------------------- 4. action-compile

    private static final class ActionCompileCase implements BenchCase {
        @Override
        public String name() {
            return "action-compile";
        }

        @Override
        public String description() {
            return "ActionCompilerSupport 编译 23 根阶段 / 27 含嵌套阶段技能（覆盖全部 23 种内置阶段）";
        }

        @Override
        public Workload setup(Path root) {
            ScriptSettings scriptSettings = ScriptSettings.defaults();
            ActionCompilerSupport compiler = new ActionCompilerSupport(
                    new StageCatalog(),
                    ActionLimits.defaults(),
                    CliBenchSupport.offlineScriptCondition(scriptSettings));
            ActionDefinition definition = new ActionDefinition(
                    "bench/action-23", "bench", "bench.yml",
                    BenchFixtures.twentyThreeRootStageDocument());
            List<ActionDiagnostic> diagnostics = compiler.diagnose(definition);
            require(diagnostics.isEmpty(), "23 阶段夹具不应有诊断：" + diagnostics);
            ActionLine line = compiler.compile(definition);
            require(line.stages().size() == 23, "根阶段应为 23，实际 " + line.stages().size());
            require(line.stageCount() == 27, "含嵌套阶段应为 27，实际 " + line.stageCount());
            Set<String> types = new HashSet<>();
            for (ActionStage stage : line.stages()) {
                collectTypes(stage, types);
            }
            Set<String> expectedTypes = Set.of(
                    "damage", "heal", "potion", "knockback", "particle", "sound", "message",
                    "title", "actionbar", "command", "give-item", "take-item", "teleport",
                    "spawn-entity", "projectile", "ray", "area", "delay", "repeat",
                    "probability", "require", "condition", "set-var");
            require(expectedTypes.size() == 23, "内置阶段类型清单应为 23 个");
            require(types.equals(expectedTypes), "夹具阶段类型应覆盖全部 23 种内置阶段，缺少 "
                    + difference(expectedTypes, types));
            long expectedChecksum = checksum(line);
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("action.rootStages", line.stages().size());
                    checks.put("action.totalStages", line.stageCount());
                    checks.put("action.stageTypes", types.size());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        ActionLine compiled = compiler.compile(definition);
                        require(checksum(compiled) == expectedChecksum, "编译结果校验和不一致");
                    }
                    return expectedChecksum;
                }
            };
        }

        private static long checksum(ActionLine line) {
            return line.stageCount() * 1_000L + line.stages().size() * 10L + line.triggerType().length();
        }

        private static void collectTypes(ActionStage stage, Set<String> types) {
            types.add(stage.type());
            for (ActionStage child : stage.children()) {
                collectTypes(child, types);
            }
            for (ActionStage child : stage.elseChildren()) {
                collectTypes(child, types);
            }
        }

        private static Set<String> difference(Set<String> expected, Set<String> actual) {
            Set<String> out = new HashSet<>(expected);
            out.removeAll(actual);
            return out;
        }
    }

    // ---------------------------------------------------------------- 5. skill-pipeline

    private static final class SkillPipelineCase implements BenchCase {
        @Override
        public String name() {
            return "skill-pipeline";
        }

        @Override
        public String description() {
            return "SimulationEngine 纯逻辑执行 clean/storm（含 octant:ember_cast 时间线采样）";
        }

        @Override
        public Workload setup(Path root) {
            OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
            ActionLine line = analysis.compiledSkills().get("clean/storm");
            require(line != null, "clean 夹具缺少已编译的 clean/storm 技能");
            SimpleParticlePresetService presets = new SimpleParticlePresetService(
                    analysis.configs().animationSettings().limits(),
                    analysis.configs().animationSettings().presets());
            ScriptSettings scriptSettings = analysis.configs().scriptSettings();
            SimulationRequest request = new SimulationRequest(
                    1, 100.0D, 20.0D, 20.0D, 20.0D, 20.0D,
                    0L, 1200L, Map.of(), "api", "world", true, 0L, "zombie",
                    List.of("octant:ember_cast"), 2);
            SimulationResult probe = SimulationEngine.run(
                    line, request, scriptSettings, presets, analysis.animations());
            require(probe.success(), "storm 纯管线执行失败：" + probe.failure() + " / " + probe.message());
            require(probe.damageDealt() == 6.0D, "storm 纯管线伤害应为 6.0，实际 " + probe.damageDealt());
            require(probe.hits() == 1, "storm 纯管线命中应为 1，实际 " + probe.hits());
            require(probe.animations().containsKey("octant:ember_cast"), "纯管线结果缺少时间线采样");
            long expectedChecksum = checksum(probe);
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("pipeline.success", true);
                    checks.put("pipeline.damage", probe.damageDealt());
                    checks.put("pipeline.hits", probe.hits());
                    checks.put("pipeline.energyCost", probe.energyCost());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        SimulationResult result = SimulationEngine.run(
                                line, request, scriptSettings, presets, analysis.animations());
                        require(result.success(), "纯管线执行失败：" + result.failure());
                        require(checksum(result) == expectedChecksum, "纯管线结果校验和不一致");
                    }
                    return expectedChecksum;
                }
            };
        }

        private static long checksum(SimulationResult result) {
            return result.hits() * 31L + result.energyCost()
                    + Double.doubleToLongBits(result.damageDealt())
                    + result.animations().get("octant:ember_cast").frames().size();
        }
    }

    // ---------------------------------------------------------------- 6. animation-evaluate

    private static final class AnimationEvaluateCase implements BenchCase {
        @Override
        public String name() {
            return "animation-evaluate";
        }

        @Override
        public String description() {
            return "SimpleAnimationService.evaluate 双轨时间线纯求值（24 tick，3+2 关键帧）";
        }

        @Override
        public Workload setup(Path root) {
            SimpleAnimationService service = new SimpleAnimationService(
                    new NoopScheduler(), AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
            AnimationDefinition definition = BenchFixtures.animationDefinition();
            service.register(definition);
            AnimationSample middle = service.evaluate(definition, 12L);
            AnimationSample end = service.evaluate(definition, 24L);
            require(middle.values().get("radius") == 1.8D, "tick 12 radius 应为 1.8，实际 "
                    + middle.values().get("radius"));
            require(end.values().get("radius") == 2.4D, "tick 24 radius 应为 2.4，实际 "
                    + end.values().get("radius"));
            require(end.finished(), "非循环时间线在 tick 24 应 finished=true");
            require(end.values().get("glow") == 1.0D, "tick 24 glow 应为 1.0，实际 "
                    + end.values().get("glow"));
            long[] expectedRadiusBits = new long[25];
            long[] expectedGlowBits = new long[25];
            long accumulator = 17L;
            for (int tick = 0; tick < 25; tick++) {
                AnimationSample sample = service.evaluate(definition, tick);
                expectedRadiusBits[tick] = Double.doubleToLongBits(sample.values().get("radius"));
                expectedGlowBits[tick] = Double.doubleToLongBits(sample.values().get("glow"));
                accumulator = accumulator * 31L + expectedRadiusBits[tick] + expectedGlowBits[tick];
            }
            final long expectedChecksum = accumulator;
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("animation.midRadius", middle.values().get("radius"));
                    checks.put("animation.endRadius", end.values().get("radius"));
                    checks.put("animation.finishedAtEnd", end.finished());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        int tick = index % 25;
                        AnimationSample sample = service.evaluate(definition, tick);
                        long radiusBits = Double.doubleToLongBits(sample.values().get("radius"));
                        long glowBits = Double.doubleToLongBits(sample.values().get("glow"));
                        require(radiusBits == expectedRadiusBits[tick] && glowBits == expectedGlowBits[tick],
                                "动画求值 tick " + tick + " 与预热期望不一致");
                    }
                    return expectedChecksum;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 7. particle-resolve

    private static final class ParticleResolveCase implements BenchCase {
        @Override
        public String name() {
            return "particle-resolve";
        }

        @Override
        public String description() {
            return "SimpleParticlePresetService.resolve flame-ring + count/radius 覆盖";
        }

        @Override
        public Workload setup(Path root) {
            SimpleParticlePresetService service = new SimpleParticlePresetService(AnimationLimits.defaults());
            Map<String, Object> overrides = Map.of("count", 32, "radius", 2.0D);
            ResolvedParticlePreset probe = service.resolve("flame-ring", overrides);
            require("octant:flame-ring".equals(probe.presetId()), "预设 ID 不符：" + probe.presetId());
            require(probe.shape() == ParticleShape.RING, "预设形状应为 RING，实际 " + probe.shape());
            require(probe.count() == 32, "覆盖后 count 应为 32，实际 " + probe.count());
            require(probe.radius() == 2.0D, "覆盖后 radius 应为 2.0，实际 " + probe.radius());
            long expectedChecksum = probe.count() * 31L + Double.doubleToLongBits(probe.radius());
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("particle.count", probe.count());
                    checks.put("particle.radius", probe.radius());
                    checks.put("particle.shape", probe.shape().name());
                    checks.put("particle.presetId", probe.presetId());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        ResolvedParticlePreset preset = service.resolve("flame-ring", overrides);
                        long current = preset.count() * 31L + Double.doubleToLongBits(preset.radius());
                        require(current == expectedChecksum && preset.shape() == ParticleShape.RING
                                && "octant:flame-ring".equals(preset.presetId()), "预设解析结果不一致");
                    }
                    return expectedChecksum;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 8. data-codec

    private static final class DataCodecCase implements BenchCase {
        @Override
        public String name() {
            return "data-codec";
        }

        @Override
        public String description() {
            return "StatStateCodec encode+decode（8 键属性快照，生产编解码器）";
        }

        @Override
        public Workload setup(Path root) {
            int keys = StatCodecBenchSupport.keys();
            int payloadBytes = StatCodecBenchSupport.payloadLength();
            long roundTrip = StatCodecBenchSupport.roundTrip();
            require(keys == 8, "属性快照键数应为 8，实际 " + keys);
            require(payloadBytes > 0, "属性快照 payload 不应为空");
            require(roundTrip == payloadBytes * 31L + keys,
                    "编解码往返校验和不符：" + roundTrip);
            require(StatCodecBenchSupport.payload().contains("base|octant:attack-power|25.0"),
                    "属性快照 payload 缺少预期键");
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("dataCodec.keys", keys);
                    checks.put("dataCodec.payloadBytes", payloadBytes);
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        require(StatCodecBenchSupport.roundTrip() == roundTrip, "编解码往返校验和不一致");
                    }
                    return roundTrip;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 9. data-cache

    private static final class DataCacheCase implements BenchCase {
        private static final int PLAYERS = 64;

        @Override
        public String name() {
            return "data-cache";
        }

        @Override
        public String description() {
            return "SimpleStatService 容器 LRU 缓存命中（64 玩家热缓存，零数据层回源）";
        }

        @Override
        public Workload setup(Path root) {
            BenchDataService data = new BenchDataService();
            SimpleStatService service = new SimpleStatService(Logger.getAnonymousLogger(), data, PLAYERS);
            UUID[] players = new UUID[PLAYERS];
            Object[] containers = new Object[PLAYERS];
            for (int index = 0; index < PLAYERS; index++) {
                players[index] = new UUID(0x0C0FFEEL, index + 1L);
                containers[index] = service.container(players[index]);
                require(containers[index] != null, "第 " + index + " 个玩家容器不应为空");
            }
            int warmFinds = data.finds();
            require(warmFinds == PLAYERS, "预热后数据层查询应恰为 " + PLAYERS + "，实际 " + warmFinds);
            require(service.container(players[0]) == containers[0], "重复访问应返回同一缓存容器");
            require(service.container(players[1]) != containers[0], "不同玩家应返回不同缓存容器");
            require(data.finds() == warmFinds, "缓存命中不应触发数据层查询");
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("dataCache.players", PLAYERS);
                    checks.put("dataCache.warmFinds", warmFinds);
                    checks.put("dataCache.hitsOnly", true);
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        int slot = index & (PLAYERS - 1);
                        Object container = service.container(players[slot]);
                        require(container == containers[slot], "缓存命中应返回同一容器");
                    }
                    require(data.finds() == warmFinds, "基准期间出现缓存未命中：数据层查询从 "
                            + warmFinds + " 增至 " + data.finds());
                    return PLAYERS * 1_000L + warmFinds;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 10. craft-quote

    private static final class CraftQuoteCase implements BenchCase {
        @Override
        public String name() {
            return "craft-quote";
        }

        @Override
        public String description() {
            return "配方查找 + 解锁判定 + CraftQuote 冻结 + 品质产物读取（1000 条配方）";
        }

        @Override
        public Workload setup(Path root) {
            BookFixture fixture = recipeBook();
            Recipe sample = fixture.book().find("bench:recipe-0").orElseThrow();
            CraftQuote quote = new CraftQuote(UUID.randomUUID(), fixture.playerId(), sample);
            require(quote.fee() == 12.5D, "报价 fee 应为 12.5，实际 " + quote.fee());
            require(quote.resultsFor("normal").size() == 1, "普通品质产物应为 1 项");
            require(fixture.book().visible(fixture.playerId()).size() == 1000, "1000 条配方应全部可见");
            long expectedChecksum = Double.doubleToLongBits(quote.fee())
                    + quote.durationTicks() + quote.ingredients().size() + quote.resultsFor("normal").size();
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("craft.recipes", fixture.book().all().size());
                    checks.put("craft.visible", fixture.book().visible(fixture.playerId()).size());
                    checks.put("craft.sampleFee", quote.fee());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        int recipeIndex = index % 1000;
                        Recipe recipe = fixture.book().find("bench:recipe-" + recipeIndex).orElseThrow();
                        require(fixture.unlock().unlocked(fixture.playerId(), recipe), "配方应已解锁");
                        CraftQuote quote = new CraftQuote(UUID.randomUUID(), fixture.playerId(), recipe);
                        require(quote.fee() == 12.5D, "报价 fee 不一致");
                        require(quote.durationTicks() == 20L + (recipeIndex % 5) * 20L, "报价时长不一致");
                        require(quote.ingredients().size() == 1 && quote.resultsFor("normal").size() == 1,
                                "报价材料/产物数量不一致");
                    }
                    return expectedChecksum;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 11. craft-filter

    private static final class CraftFilterCase implements BenchCase {
        @Override
        public String name() {
            return "craft-filter";
        }

        @Override
        public String description() {
            return "SimpleRecipeBook.visible 过滤 1000 条配方（含逐条解锁判定）";
        }

        @Override
        public Workload setup(Path root) {
            BookFixture fixture = recipeBook();
            require(fixture.book().all().size() == 1000, "配方总数应为 1000");
            require(fixture.book().visible(fixture.playerId()).size() == 1000, "可见配方应为 1000");
            return new Workload() {
                @Override
                public Map<String, Object> checks() {
                    Map<String, Object> checks = new LinkedHashMap<>();
                    checks.put("craftFilter.recipes", fixture.book().all().size());
                    checks.put("craftFilter.visible", fixture.book().visible(fixture.playerId()).size());
                    return checks;
                }

                @Override
                public long run(int iterations) {
                    for (int index = 0; index < iterations; index++) {
                        int visible = fixture.book().visible(fixture.playerId()).size();
                        require(visible == 1000, "可见配方数异常：" + visible);
                    }
                    return 1000L;
                }
            };
        }
    }

    // ---------------------------------------------------------------- 公共辅助

    private record BookFixture(SimpleRecipeBook book, UUID playerId, UnlockService unlock) {
    }

    private static BookFixture recipeBook() {
        UnlockService unlock = (playerId, recipe) -> true;
        SimpleRecipeBook book = new SimpleRecipeBook(() -> unlock);
        List<ItemRef> ingredients = List.of(ItemRef.of("minecraft", "iron_ingot", 2));
        List<ItemRef> results = List.of(ItemRef.of("minecraft", "iron_ingot", 1));
        for (int index = 0; index < 1000; index++) {
            Recipe recipe = Recipe.builder("bench:recipe-" + index, "bench")
                    .ingredients(ingredients)
                    .results(results)
                    .durationTicks(20L + (index % 5) * 20L)
                    .fee(12.5D)
                    .successChance(0.9D)
                    .experience(3)
                    .build();
            book.register(recipe);
        }
        return new BookFixture(book, UUID.fromString("00000000-0000-0000-0000-000000000001"), unlock);
    }

    private static Number number(Object value) {
        require(value instanceof Number, "预期 JSON 数字，实际 " + value);
        return (Number) value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
