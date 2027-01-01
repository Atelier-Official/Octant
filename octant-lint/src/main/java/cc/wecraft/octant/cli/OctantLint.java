package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.cli.simulate.SimulationEngine;
import cc.wecraft.octant.cli.simulate.SimulationRequest;
import cc.wecraft.octant.cli.simulate.SimulationResult;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * octant-lint 命令行入口：纯 JVM 离线校验与模拟目标执行，不启动服务端、不依赖 Bukkit。
 *
 * <p>退出码：0 通过/模拟成功；1 lint 有错误（strict 下含告警）或模拟执行业务失败；
 * 2 用法错误、根目录不存在、技能不存在或编译失败、模拟请求非法。</p>
 */
public final class OctantLint {

    public static final String VERSION = "1.4.0";
    public static final String DEFAULT_ROOT = "plugins/Octant";

    private OctantLint() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args == null || args.length == 0) {
            printHelp(err);
            return 2;
        }
        String command = args[0];
        String[] rest = new String[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        return switch (command) {
            case "help", "--help", "-h" -> {
                printHelp(out);
                yield 0;
            }
            case "version", "--version" -> {
                out.println("octant-lint " + VERSION);
                yield 0;
            }
            case "lint" -> runLint(rest, out, err);
            case "simulate", "sim" -> runSimulate(rest, out, err);
            default -> {
                err.println("octant-lint: 未知子命令 " + command);
                printHelp(err);
                yield 2;
            }
        };
    }

    // ---------------------------------------------------------------- lint

    private static int runLint(String[] args, PrintStream out, PrintStream err) {
        String rootText = null;
        boolean json = false;
        boolean strict = false;
        for (int index = 0; index < args.length; index++) {
            String arg = args[index];
            switch (arg) {
                case "--help", "-h" -> {
                    out.print(lintUsage());
                    return 0;
                }
                case "--json" -> json = true;
                case "--strict" -> strict = true;
                case "--format" -> {
                    String value = nextValue(args, ++index, "--format", err);
                    if (value == null) {
                        return 2;
                    }
                    if ("json".equalsIgnoreCase(value)) {
                        json = true;
                    } else if ("text".equalsIgnoreCase(value)) {
                        json = false;
                    } else {
                        err.println("octant-lint: --format 只能是 text 或 json，实际为 " + value);
                        return 2;
                    }
                }
                case "--root" -> {
                    String value = nextValue(args, ++index, "--root", err);
                    if (value == null) {
                        return 2;
                    }
                    rootText = value;
                }
                default -> {
                    if (arg.startsWith("--root=")) {
                        rootText = arg.substring("--root=".length());
                    } else if (arg.startsWith("--format=")) {
                        String value = arg.substring("--format=".length());
                        if ("json".equalsIgnoreCase(value)) {
                            json = true;
                        } else if ("text".equalsIgnoreCase(value)) {
                            json = false;
                        } else {
                            err.println("octant-lint: --format 只能是 text 或 json，实际为 " + value);
                            return 2;
                        }
                    } else if (arg.startsWith("-")) {
                        err.println("octant-lint: 未知选项 " + arg);
                        err.print(lintUsage());
                        return 2;
                    } else if (rootText == null) {
                        rootText = arg;
                    } else {
                        err.println("octant-lint: 多余的位置参数 " + arg);
                        err.print(lintUsage());
                        return 2;
                    }
                }
            }
        }
        String rootDisplay = rootText == null || rootText.isBlank() ? DEFAULT_ROOT : rootText.trim();
        Path root = Path.of(rootDisplay);
        if (!Files.isDirectory(root)) {
            err.println("octant-lint: 根目录不存在或不是目录：" + rootDisplay);
            return 2;
        }
        OfflineWorkspace.Analysis analysis;
        try {
            analysis = OfflineWorkspace.analyze(root, rootDisplay);
        } catch (RuntimeException error) {
            err.println("octant-lint: 校验失败：" + describe(error));
            return 2;
        }
        LintReport report = analysis.report();
        if (json) {
            out.println(report.toJson(strict, VERSION));
        } else {
            out.println(report.formatText(strict, VERSION));
        }
        return report.exitCode(strict);
    }

    // ---------------------------------------------------------------- simulate

    private static int runSimulate(String[] args, PrintStream out, PrintStream err) {
        String rootText = DEFAULT_ROOT;
        String skill = null;
        int targetCount = SimulationRequest.DEFAULT_TARGET_COUNT;
        double energy = SimulationRequest.DEFAULT_ENERGY;
        double casterHealth = SimulationRequest.DEFAULT_CASTER_HEALTH;
        double casterMaxHealth = SimulationRequest.DEFAULT_CASTER_MAX_HEALTH;
        double targetHealth = SimulationRequest.DEFAULT_TARGET_HEALTH;
        double targetMaxHealth = SimulationRequest.DEFAULT_TARGET_MAX_HEALTH;
        long seed = 0L;
        long maxTicks = SimulationRequest.DEFAULT_MAX_TICKS;
        String trigger = "api";
        String world = "world";
        String targetType = "zombie";
        boolean permission = true;
        long cooldownRemaining = 0L;
        int animationStep = 0;
        boolean json = false;
        Map<String, Object> variables = new LinkedHashMap<>();
        List<String> animationIds = new ArrayList<>();

        for (int index = 0; index < args.length; index++) {
            String arg = args[index];
            String inline = null;
            String name = arg;
            int eq = arg.indexOf('=');
            if (arg.startsWith("--") && eq > 2) {
                name = arg.substring(0, eq);
                inline = arg.substring(eq + 1);
            }
            switch (name) {
                case "--help", "-h" -> {
                    out.print(simulateUsage());
                    return 0;
                }
                case "--json" -> json = true;
                case "--root", "--skill", "--targets", "--energy", "--hp", "--max-hp",
                        "--target-hp", "--target-max-hp", "--seed", "--max-ticks", "--var",
                        "--trigger", "--world", "--target-type", "--permission",
                        "--cooldown-remaining", "--animation", "--animation-step" -> {
                    String value;
                    if (inline != null) {
                        value = inline;
                    } else {
                        value = nextValue(args, ++index, name, err);
                        if (value == null) {
                            return 2;
                        }
                    }
                    switch (name) {
                        case "--root" -> rootText = value;
                        case "--skill" -> skill = value.trim();
                        case "--targets" -> {
                            Integer parsed = parseInt(value, "--targets", err);
                            if (parsed == null) {
                                return 2;
                            }
                            targetCount = parsed;
                        }
                        case "--energy" -> {
                            Double parsed = parseDouble(value, "--energy", err);
                            if (parsed == null) {
                                return 2;
                            }
                            energy = parsed;
                        }
                        case "--hp" -> {
                            Double parsed = parseDouble(value, "--hp", err);
                            if (parsed == null) {
                                return 2;
                            }
                            casterHealth = parsed;
                        }
                        case "--max-hp" -> {
                            Double parsed = parseDouble(value, "--max-hp", err);
                            if (parsed == null) {
                                return 2;
                            }
                            casterMaxHealth = parsed;
                        }
                        case "--target-hp" -> {
                            Double parsed = parseDouble(value, "--target-hp", err);
                            if (parsed == null) {
                                return 2;
                            }
                            targetHealth = parsed;
                        }
                        case "--target-max-hp" -> {
                            Double parsed = parseDouble(value, "--target-max-hp", err);
                            if (parsed == null) {
                                return 2;
                            }
                            targetMaxHealth = parsed;
                        }
                        case "--seed" -> {
                            Long parsed = parseLong(value, "--seed", err);
                            if (parsed == null) {
                                return 2;
                            }
                            seed = parsed;
                        }
                        case "--max-ticks" -> {
                            Long parsed = parseLong(value, "--max-ticks", err);
                            if (parsed == null) {
                                return 2;
                            }
                            maxTicks = parsed;
                        }
                        case "--var" -> {
                            int split = value.indexOf('=');
                            if (split <= 0) {
                                err.println("octant-lint: --var 需要 key=value，实际为 " + value);
                                return 2;
                            }
                            String key = value.substring(0, split).trim();
                            String raw = value.substring(split + 1);
                            if (key.isEmpty()) {
                                err.println("octant-lint: --var 变量名不能为空");
                                return 2;
                            }
                            variables.put(key, parseScalar(raw));
                        }
                        case "--trigger" -> trigger = value.trim();
                        case "--world" -> world = value.trim();
                        case "--target-type" -> targetType = value.trim();
                        case "--permission" -> {
                            if ("true".equalsIgnoreCase(value)) {
                                permission = true;
                            } else if ("false".equalsIgnoreCase(value)) {
                                permission = false;
                            } else {
                                err.println("octant-lint: --permission 只能是 true 或 false，实际为 " + value);
                                return 2;
                            }
                        }
                        case "--cooldown-remaining" -> {
                            Long parsed = parseLong(value, "--cooldown-remaining", err);
                            if (parsed == null) {
                                return 2;
                            }
                            cooldownRemaining = parsed;
                        }
                        case "--animation" -> {
                            if (value.isBlank()) {
                                err.println("octant-lint: --animation 不能为空");
                                return 2;
                            }
                            animationIds.add(value.trim());
                        }
                        case "--animation-step" -> {
                            Integer parsed = parseInt(value, "--animation-step", err);
                            if (parsed == null) {
                                return 2;
                            }
                            animationStep = parsed;
                        }
                        default -> throw new IllegalStateException("unreachable: " + name);
                    }
                }
                default -> {
                    err.println("octant-lint: 未知选项 " + arg);
                    err.print(simulateUsage());
                    return 2;
                }
            }
        }
        if (skill == null || skill.isBlank()) {
            err.println("octant-lint: simulate 需要 --skill <namespace/skill>");
            err.print(simulateUsage());
            return 2;
        }
        Path root = Path.of(rootText);
        if (!Files.isDirectory(root)) {
            err.println("octant-lint: 根目录不存在或不是目录：" + rootText);
            return 2;
        }
        OfflineWorkspace.Analysis analysis;
        try {
            analysis = OfflineWorkspace.analyze(root, rootText);
        } catch (RuntimeException error) {
            err.println("octant-lint: 校验失败：" + describe(error));
            return 2;
        }
        ActionLine line = resolveCompiledSkill(analysis, skill, err);
        if (line == null) {
            return 2;
        }
        SimulationRequest request;
        try {
            request = new SimulationRequest(
                    targetCount, energy, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                    seed, maxTicks, variables, trigger, world, permission, cooldownRemaining,
                    targetType, animationIds, animationStep);
        } catch (IllegalArgumentException error) {
            err.println("octant-lint: 模拟参数非法：" + error.getMessage());
            return 2;
        }
        SimulationResult result;
        try {
            SimpleParticlePresetService presets = new SimpleParticlePresetService(
                    analysis.configs().animationSettings().limits(),
                    analysis.configs().animationSettings().presets());
            result = SimulationEngine.run(
                    line, request, analysis.configs().scriptSettings(), presets, analysis.animations());
        } catch (IllegalArgumentException error) {
            err.println("octant-lint: " + error.getMessage());
            return 2;
        } catch (RuntimeException error) {
            err.println("octant-lint: 模拟执行失败：" + describe(error));
            return 2;
        }
        if (json) {
            out.println(result.toJson(VERSION));
        } else {
            out.println(result.formatText());
        }
        if (result.success()) {
            printSimulateHints(analysis, line, err);
        }
        return result.success() ? 0 : 1;
    }

    private static void printSimulateHints(OfflineWorkspace.Analysis analysis, ActionLine line, PrintStream err) {
        for (ActionLint.SkillOutcome outcome : analysis.outcomes()) {
            if (outcome.line() != line) {
                continue;
            }
            for (LintIssue issue : outcome.issues()) {
                if (issue.severity() != LintIssue.Severity.WARNING) {
                    continue;
                }
                if ("LINT_CUSTOM_ITEM_UNKNOWN".equals(issue.code())
                        || "LINT_CUSTOM_ITEM_MATERIAL".equals(issue.code())) {
                    err.println("octant-lint: 提示：" + issue.formatText());
                }
            }
            return;
        }
    }

    private static ActionLine resolveCompiledSkill(OfflineWorkspace.Analysis analysis, String requested, PrintStream err) {
        Map<String, ActionLine> compiled = analysis.compiledSkills();
        ActionLine line = compiled.get(requested);
        if (line != null) {
            return line;
        }
        List<ActionLint.SkillOutcome> broken = new ArrayList<>();
        for (ActionLint.SkillOutcome outcome : analysis.outcomes()) {
            if (outcome.line() == null && outcome.id().equals(requested)) {
                broken.add(outcome);
            }
        }
        if (broken.size() == 1) {
            reportBrokenSkill(requested, broken.get(0), err);
            return null;
        }
        if (!requested.contains("/")) {
            for (ActionLint.SkillOutcome outcome : analysis.outcomes()) {
                if (outcome.line() == null && shortName(outcome.id()).equals(requested)) {
                    broken.add(outcome);
                }
            }
            if (broken.size() == 1) {
                reportBrokenSkill(broken.get(0).id(), broken.get(0), err);
                return null;
            }
            if (broken.size() > 1) {
                err.println("octant-lint: 短名 " + requested + " 匹配多个编译失败的技能，请写完整 ID："
                        + String.join(", ", broken.stream().map(ActionLint.SkillOutcome::id).toList()));
                return null;
            }
        }
        List<String> suffixMatches = new ArrayList<>();
        if (!requested.contains("/")) {
            for (String id : compiled.keySet()) {
                if (shortName(id).equals(requested)) {
                    suffixMatches.add(id);
                }
            }
        }
        if (suffixMatches.size() == 1) {
            return compiled.get(suffixMatches.get(0));
        }
        if (suffixMatches.size() > 1) {
            err.println("octant-lint: 技能短名 " + requested + " 匹配多个技能，请写完整 ID：" + String.join(", ", suffixMatches));
            return null;
        }
        err.println("octant-lint: 未找到技能 " + requested
                + "（已编译：" + (compiled.isEmpty() ? "无" : String.join(", ", new TreeSet<>(compiled.keySet()))) + "）");
        return null;
    }

    private static void reportBrokenSkill(String displayId, ActionLint.SkillOutcome outcome, PrintStream err) {
        err.println("octant-lint: 技能 " + displayId + " 存在但未通过离线编译，请先运行 lint 查看诊断");
        for (LintIssue issue : outcome.issues()) {
            err.println("  " + issue.formatText());
        }
    }

    private static String shortName(String id) {
        int slash = id.indexOf('/');
        return slash >= 0 ? id.substring(slash + 1) : id;
    }

    // ---------------------------------------------------------------- arg helpers

    private static String nextValue(String[] args, int index, String option, PrintStream err) {
        if (index >= args.length) {
            err.println("octant-lint: 选项 " + option + " 缺少取值");
            return null;
        }
        return args[index];
    }

    private static Integer parseInt(String raw, String option, PrintStream err) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException error) {
            err.println("octant-lint: " + option + " 需要整数，实际为 " + raw);
            return null;
        }
    }

    private static Long parseLong(String raw, String option, PrintStream err) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException error) {
            err.println("octant-lint: " + option + " 需要整数，实际为 " + raw);
            return null;
        }
    }

    private static Double parseDouble(String raw, String option, PrintStream err) {
        try {
            double value = Double.parseDouble(raw.trim());
            if (!Double.isFinite(value)) {
                err.println("octant-lint: " + option + " 需要有限数字，实际为 " + raw);
                return null;
            }
            return value;
        } catch (NumberFormatException error) {
            err.println("octant-lint: " + option + " 需要数字，实际为 " + raw);
            return null;
        }
    }

    private static Object parseScalar(String raw) {
        String trimmed = raw.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        try {
            long longValue = Long.parseLong(trimmed);
            if (longValue >= Integer.MIN_VALUE && longValue <= Integer.MAX_VALUE) {
                return (int) longValue;
            }
            return longValue;
        } catch (NumberFormatException ignored) {
            // fall through
        }
        try {
            double doubleValue = Double.parseDouble(trimmed);
            if (Double.isFinite(doubleValue)) {
                return doubleValue;
            }
        } catch (NumberFormatException ignored) {
            // fall through
        }
        return raw;
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    // ---------------------------------------------------------------- usage

    private static void printHelp(PrintStream out) {
        out.print(usage());
    }

    private static String usage() {
        return """
                octant-lint %s — Octant 纯 JVM 离线校验与模拟目标工具（不启动服务端）
                用法:
                  octant-lint lint [选项] [root]
                  octant-lint simulate [选项]
                  octant-lint help | version
                退出码:
                  0  通过（lint 无错误；simulate 执行成功）
                  1  lint 存在 ERROR（--strict 下存在 WARNING）；simulate 执行业务失败
                  2  用法/IO 错误、根目录不存在、技能不存在或编译失败、模拟参数非法

                运行 `octant-lint lint --help` 或 `octant-lint simulate --help` 查看详细选项。
                """.formatted(VERSION);
    }

    private static String lintUsage() {
        return """
                octant-lint lint [选项] [root]
                  root                 默认 %s（plugins/Octant 数据目录；同时校验 recipes/*.yml 与 resourcepack/manifest.yml）
                  --root <dir>         显式指定数据根目录
                  --json               输出 JSON 报告（等价 --format json）
                  --format text|json   输出格式，默认 text
                  --strict             把 WARNING 也视为失败（退出码 1）
                  -h, --help           显示本帮助
                """.formatted(DEFAULT_ROOT);
    }

    private static String simulateUsage() {
        return """
                octant-lint simulate --skill <namespace/skill> [选项]
                  --root <dir>             数据根目录，默认 %s
                  --skill <id>             必填；精确 `<namespace>/<key>`，无命名空间时可唯一短名匹配
                  --targets <n>            虚拟目标池数量（默认 1，0..256）
                  --energy <num>           虚拟能量池初始值（默认 100）
                  --hp <num> / --max-hp <num>                施法者生命（默认 20/20）
                  --target-hp <num> / --target-max-hp <num>  虚拟目标生命（默认 20/20）
                  --seed <long>            概率阶段随机种子（默认 0）
                  --max-ticks <long>       模拟时钟上限 tick（默认 1200，1..72000）
                  --var <key=value>        初始上下文变量，可重复；布尔/整数/小数自动解析，禁止 energy
                  --trigger <name>         触发来源（默认 api，模板变量 trigger）
                  --world <name>           模板变量 world（默认 world）
                  --target-type <type>     虚拟目标类型（默认 zombie）
                  --permission true|false  是否拥有技能权限（默认 true）
                  --cooldown-remaining <t> 模拟「释放前已有冷却剩余 tick」（默认 0）
                  --animation <id>         采样时间线 ID，可重复；省略不采样
                  --animation-step <n>     时间线采样步长 tick；0=自动 max(1, ceil(duration/120))
                  --json                   输出 JSON（等价 --format json）
                  -h, --help               显示本帮助

                注意：模拟是纯 JVM 近似执行，不跑护甲/事件/药水注册表/真实几何/背包与命令派发，
                不能替代四端探针与真实服务端验收。详见 docs/48-离线校验与模拟目标.md。
                """.formatted(DEFAULT_ROOT);
    }
}
