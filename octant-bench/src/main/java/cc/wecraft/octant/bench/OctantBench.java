package cc.wecraft.octant.bench;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * octant-bench 命令行入口：纯 JVM 性能基准 harness，不启动服务端、不依赖 Bukkit。
 *
 * <p>退出码：0 全部用例完成且校验和稳定；1 任用例准备/执行/一致性检查失败；
 * 2 用法错误、根目录不存在或 clean 夹具不完整。</p>
 */
public final class OctantBench {

    public static final String VERSION = "1.4.0";
    public static final String DEFAULT_ROOT = "examples/lint/clean";

    private static final List<String> REQUIRED_FILES = List.of(
            "octant.yml",
            "modules/action.yml",
            "modules/script.yml",
            "modules/animation.yml",
            "action/skills/clean.yml",
            "animations/clean.yml");

    private OctantBench() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        BenchOptions options;
        try {
            options = BenchOptions.parse(args);
        } catch (BenchOptions.UsageException error) {
            err.println("octant-bench: " + error.getMessage());
            err.print(usage());
            return 2;
        }
        if (options.help()) {
            out.print(usage());
            return 0;
        }
        if (options.version()) {
            out.print("octant-bench " + VERSION + "\n");
            return 0;
        }
        Path root = options.root();
        if (!Files.isDirectory(root)) {
            err.println("octant-bench: 根目录不存在或不是目录：" + root);
            return 2;
        }
        for (String relative : REQUIRED_FILES) {
            if (!Files.isRegularFile(root.resolve(relative))) {
                err.println("octant-bench: 基准夹具不完整，缺少 " + relative
                        + "（--root 必须指向 examples/lint/clean）");
                return 2;
            }
        }
        BenchReport report = BenchHarness.run(root, options, BenchCases.all(), VERSION);
        if (options.json()) {
            out.print(report.toJson());
        } else {
            out.print(report.formatText());
        }
        return report.ok() ? 0 : 1;
    }

    static String usage() {
        return """
                octant-bench %s — 纯 JVM 性能基准 harness（不启动服务端、不访问网络）

                用法：
                  java -jar octant-bench-<版本>.jar [--root <clean 夹具目录>] [--json] [--rounds N] [--warmup N]
                  python tools/octant-bench.py [--json]
                  python tools/verify-bench.py

                选项：
                  --root <目录>     clean 夹具根目录（默认 examples/lint/clean；需含 octant.yml 与 modules/*.yml）
                  --json            输出固定键 JSON 报告（门禁用；默认文本）
                  --format <格式>   text 或 json
                  --rounds <N>      计时采样轮数 1..50（默认 7）
                  --warmup <N>      预热轮数 0..20（默认 2）
                  --version         打印版本
                  --help, -h        打印本帮助

                用例（unit 均为 ns/op；每轮按约 25ms 自动校准批量大小）：
                  config-load         lint 同源配置解析（octant.yml + modules/{action,script,animation}.yml）
                  lint                octant-lint lint --strict --json 端到端 CLI
                  simulate            octant-lint simulate clean/storm + 时间线采样 CLI
                  action-compile      ActionCompilerSupport 编译 23 根阶段/27 含嵌套阶段技能
                  skill-pipeline      SimulationEngine 纯逻辑执行 clean/storm（含时间线采样）
                  animation-evaluate  SimpleAnimationService.evaluate 时间线纯求值
                  particle-resolve    SimpleParticlePresetService.resolve 预设解析
                  data-codec          StatStateCodec encode+decode（8 键属性快照）
                  data-cache          SimpleStatService 容器 LRU 缓存命中（64 玩家）
                  craft-quote         配方查找 + 解锁判定 + CraftQuote 冻结 + 品质产物读取
                  craft-filter        SimpleRecipeBook.visible 过滤 1000 条配方

                说明：
                  - 基准只测纯 JVM 逻辑，不代表真实服务端 MSPT、TPS、内存或 SQLite/MySQL I/O；
                  - 单条用例的 checks 为夹具/语义检查点，失败时退出码 1；报告始终输出；
                  - 阈值防回归在 tools/verify-bench.py，本工具本身不按机器型号裁剪数字。
                """.formatted(VERSION);
    }
}
