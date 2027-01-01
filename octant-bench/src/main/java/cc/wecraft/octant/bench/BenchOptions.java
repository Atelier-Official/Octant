package cc.wecraft.octant.bench;

import java.nio.file.Path;

/**
 * octant-bench 命令行参数；只做语法与范围校验，夹具完整性由 {@link OctantBench} 检查。
 */
record BenchOptions(
        Path root,
        boolean json,
        int rounds,
        int warmupRounds,
        boolean help,
        boolean version
) {

    static final int DEFAULT_ROUNDS = 7;
    static final int DEFAULT_WARMUP = 2;
    static final int MAX_ROUNDS = 50;
    static final int MAX_WARMUP = 20;

    static final class UsageException extends Exception {
        UsageException(String message) {
            super(message);
        }
    }

    static BenchOptions parse(String[] args) throws UsageException {
        String rootText = null;
        boolean json = false;
        int rounds = DEFAULT_ROUNDS;
        int warmup = DEFAULT_WARMUP;
        boolean help = false;
        boolean version = false;
        if (args == null) {
            args = new String[0];
        }
        for (int index = 0; index < args.length; index++) {
            String arg = args[index];
            switch (arg) {
                case "--help", "-h" -> help = true;
                case "--version" -> version = true;
                case "--json" -> json = true;
                case "--text" -> json = false;
                case "--root" -> {
                    rootText = requireValue(rootText, arg, next(args, ++index, arg));
                }
                case "--rounds" -> rounds = parseBounded(next(args, ++index, arg), "--rounds", 1, MAX_ROUNDS);
                case "--warmup" -> warmup = parseBounded(next(args, ++index, arg), "--warmup", 0, MAX_WARMUP);
                case "--format" -> {
                    String value = next(args, ++index, arg);
                    if ("json".equalsIgnoreCase(value)) {
                        json = true;
                    } else if ("text".equalsIgnoreCase(value)) {
                        json = false;
                    } else {
                        throw new UsageException("--format 只能是 text 或 json，实际为 " + value);
                    }
                }
                default -> {
                    if (arg.startsWith("--root=")) {
                        rootText = requireValue(rootText, "--root", arg.substring("--root=".length()));
                    } else if (arg.startsWith("--rounds=")) {
                        rounds = parseBounded(arg.substring("--rounds=".length()), "--rounds", 1, MAX_ROUNDS);
                    } else if (arg.startsWith("--warmup=")) {
                        warmup = parseBounded(arg.substring("--warmup=".length()), "--warmup", 0, MAX_WARMUP);
                    } else if (arg.startsWith("--format=")) {
                        String value = arg.substring("--format=".length());
                        if ("json".equalsIgnoreCase(value)) {
                            json = true;
                        } else if ("text".equalsIgnoreCase(value)) {
                            json = false;
                        } else {
                            throw new UsageException("--format 只能是 text 或 json，实际为 " + value);
                        }
                    } else if (arg.startsWith("-")) {
                        throw new UsageException("未知选项 " + arg);
                    } else {
                        rootText = requireValue(rootText, "位置参数 root", arg);
                    }
                }
            }
        }
        Path root = Path.of(rootText == null || rootText.isBlank() ? OctantBench.DEFAULT_ROOT : rootText.trim());
        return new BenchOptions(root, json, rounds, warmup, help, version);
    }

    private static String next(String[] args, int index, String option) throws UsageException {
        if (index >= args.length) {
            throw new UsageException(option + " 缺少参数值");
        }
        return args[index];
    }

    private static String requireValue(String existing, String option, String value) throws UsageException {
        if (existing != null) {
            throw new UsageException("重复指定根目录（" + option + "）");
        }
        if (value == null || value.isBlank()) {
            throw new UsageException(option + " 参数值不能为空");
        }
        return value.trim();
    }

    private static int parseBounded(String text, String option, int min, int max) throws UsageException {
        int value;
        try {
            value = Integer.parseInt(text.trim());
        } catch (NumberFormatException error) {
            throw new UsageException(option + " 需要整数，实际为 " + text);
        }
        if (value < min || value > max) {
            throw new UsageException(option + " 必须在 " + min + ".." + max + "，实际为 " + value);
        }
        return value;
    }
}
