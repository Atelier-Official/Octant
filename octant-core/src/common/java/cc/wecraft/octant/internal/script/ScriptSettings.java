package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.script.ExpressionLimits;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code modules/script.yml} 的解析与校验结果。
 *
 * <p>限额必须落在安全区间内（防止管理员误配出无限步数/超长表达式）；变量白名单
 * 只接受合法标识符，关键字与重复项一律拒绝或去重，避免写出永远匹配不到的条目。</p>
 */
public final class ScriptSettings {

    /** 默认白名单：17 个（角色 9 + 目标 6 + 业务 2）。 */
    public static final List<String> DEFAULT_WHITELIST = List.of(
            "health", "max_health", "health_percent", "food", "level", "sneaking", "on_ground",
            "world", "trigger", "energy", "combo",
            "target_exists", "target_health", "target_max_health", "target_health_percent",
            "target_type", "target_tags");

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> RESERVED = Set.of("true", "false", "and", "or", "not");
    private static final int MAX_WHITELIST = 128;

    private final ExpressionLimits limits;
    private final List<String> whitelist;

    public ScriptSettings(ExpressionLimits limits, List<String> whitelist) {
        this.limits = limits;
        this.whitelist = List.copyOf(whitelist);
    }

    /** 默认设置（与 resources/modules/script.yml 一致）。 */
    public static ScriptSettings defaults() {
        return new ScriptSettings(ExpressionLimits.defaults(), DEFAULT_WHITELIST);
    }

    /**
     * 从配置读取并校验。
     *
     * @throws IllegalArgumentException 任一字段越界或白名单非法（消息含具体路径）
     */
    public static ScriptSettings from(ConfigFile config) {
        int maxLength = intIn(config, "limits.max-length", 512, 16, 4096);
        int maxSteps = intIn(config, "limits.max-steps", 128, 1, 10000);
        int maxDepth = intIn(config, "limits.max-depth", 16, 1, 64);
        int timeoutMillis = intIn(config, "limits.timeout-ms", 5, 1, 1000);
        int cacheSize = intIn(config, "limits.cache-size", 256, 0, 4096);
        List<String> whitelist;
        if (config.has("variables.whitelist")) {
            whitelist = validateWhitelist(config.getStringList("variables.whitelist"));
        } else {
            whitelist = DEFAULT_WHITELIST;
        }
        return new ScriptSettings(
                new ExpressionLimits(maxLength, maxSteps, maxDepth, timeoutMillis, cacheSize), whitelist);
    }

    public ExpressionLimits limits() {
        return limits;
    }

    public List<String> whitelist() {
        return whitelist;
    }

    private static int intIn(ConfigFile config, String path, int fallback, int min, int max) {
        if (!config.has(path)) {
            return fallback;
        }
        int value;
        try {
            value = config.getInt(path, fallback);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException(path + " 必须是整数");
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(path + " 必须在 " + min + ".." + max + "，实际 " + value);
        }
        return value;
    }

    private static List<String> validateWhitelist(List<String> raw) {
        Set<String> unique = new LinkedHashSet<>();
        for (String entry : raw) {
            if (entry == null || entry.isBlank()) {
                throw new IllegalArgumentException("variables.whitelist 不能包含空变量名");
            }
            String name = entry.trim();
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("variables.whitelist 含非法变量名：" + name
                        + "（只允许字母/数字/下划线，且不能以数字开头）");
            }
            if (RESERVED.contains(name)) {
                throw new IllegalArgumentException("variables.whitelist 不能使用保留字：" + name);
            }
            unique.add(name);
        }
        if (unique.size() > MAX_WHITELIST) {
            throw new IllegalArgumentException("variables.whitelist 最多 " + MAX_WHITELIST + " 个变量，实际 " + unique.size());
        }
        return List.copyOf(new ArrayList<>(unique));
    }
}
