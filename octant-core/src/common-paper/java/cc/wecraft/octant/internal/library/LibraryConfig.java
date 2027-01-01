package cc.wecraft.octant.internal.library;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * libraries.yml 的不可变语义模型与校验器。
 *
 * <p>配置错误必须在 loader 阶段就暴露：如果等下载时才发现 group 为空、
 * 哈希不是 64 位、源不是 HTTPS，就会在启动路径里产生不可控的失败面。
 * 因此本类只负责“把 map 变成强类型对象”，所有后续代码拿到的坐标、
 * 版本和哈希都已经通过格式校验。</p>
 *
 * <p>P1 只支持 YAML 子集；JSON5 留给 config 模块的模块配置，不用于
 * 启动期库加载，避免 loader 依赖尚未初始化的配置服务。</p>
 */
final class LibraryConfig {

    static final int SCHEMA_VERSION = 1;
    private static final String DEFAULT_OFFLINE_BUNDLE = "offline-libs.zip";
    private static final Set<String> MODES = Set.of("online-first", "offline");
    private static final Set<String> PROVIDERS = Set.of("server-first", "loader-only");

    private final String mode;
    private final Offline offline;
    private final List<Source> sources;
    private final List<Entry> entries;
    private final Limits limits;

    private LibraryConfig(String mode, Offline offline, List<Source> sources,
                          List<Entry> entries, Limits limits) {
        this.mode = mode;
        this.offline = offline;
        this.sources = sources;
        this.entries = entries;
        this.limits = limits;
    }

    static LibraryConfig parse(Map<String, Object> root, String sourceName) {
        int schema = integer(root.get("schema-version"), 0, "schema-version", sourceName);
        if (schema != SCHEMA_VERSION) {
            throw new LibraryException("LIB001", sourceName + " schema-version 必须是 "
                    + SCHEMA_VERSION + "，实际为 " + schema);
        }

        String mode = string(root.get("mode"), "online-first").toLowerCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw new LibraryException("LIB001", sourceName + " mode 只允许 online-first 或 offline");
        }

        Map<String, Object> offlineMap = map(root.get("offline"), "offline", sourceName);
        String bundle = string(offlineMap.get("bundle"), DEFAULT_OFFLINE_BUNDLE);
        ensureRelative(bundle, "offline.bundle", sourceName);
        String offlineHash = string(offlineMap.get("sha256"), "");
        if (!offlineHash.isBlank()) {
            ensureSha(offlineHash, "offline.sha256", sourceName);
        }

        List<Source> sources = parseSources(root.get("sources"), sourceName);
        if (mode.equals("online-first") && sources.stream().noneMatch(Source::enabled)) {
            // offline 模式允许没有可用源；online-first 没有源等价于永远走离线包，
            // 这还能工作，但必须明确提示，避免服主以为自己在联网。
            throw new LibraryException("LIB001", sourceName
                    + " mode=online-first 但没有任何 enabled 的下载源");
        }

        List<Entry> entries = parseEntries(root.get("libraries"), sourceName);
        if (entries.isEmpty()) {
            throw new LibraryException("LIB001", sourceName + " libraries 不能为空");
        }

        Map<String, Object> limitsMap = map(root.get("limits"), "limits", sourceName);
        Limits limits = new Limits(
                positiveInt(limitsMap.get("connect-timeout-ms"), 10_000, "limits.connect-timeout-ms", sourceName),
                positiveInt(limitsMap.get("read-timeout-ms"), 30_000, "limits.read-timeout-ms", sourceName),
                positiveInt(limitsMap.get("total-timeout-ms"), 60_000, "limits.total-timeout-ms", sourceName),
                Math.max(0, integer(limitsMap.get("retries"), 2, "limits.retries", sourceName)),
                positiveLong(limitsMap.get("max-single-bytes"), 20L * 1024 * 1024,
                        "limits.max-single-bytes", sourceName),
                positiveLong(limitsMap.get("max-total-bytes"), 100L * 1024 * 1024,
                        "limits.max-total-bytes", sourceName),
                parseMaxClassMajor(limitsMap.get("max-class-major"), sourceName)
        );

        return new LibraryConfig(mode, new Offline(bundle, offlineHash), sources, entries, limits);
    }

    private static List<Source> parseSources(Object raw, String sourceName) {
        List<Object> list = list(raw, "sources", sourceName);
        List<Source> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < list.size(); index++) {
            Map<String, Object> item = map(list.get(index), "sources[" + index + "]", sourceName);
            String id = requiredString(item, "id", "sources[" + index + "]", sourceName);
            if (!ids.add(id)) {
                throw new LibraryException("LIB001", sourceName + " 下载源 id 重复: " + id);
            }
            String url = requiredString(item, "url", "sources[" + index + "]", sourceName);
            String normalized = validateHttpsRoot(url, "sources[" + index + "].url", sourceName);
            boolean enabled = bool(item.get("enabled"), true);
            result.add(new Source(id, normalized, enabled));
        }
        return List.copyOf(result);
    }

    private static List<Entry> parseEntries(Object raw, String sourceName) {
        List<Object> list = list(raw, "libraries", sourceName);
        List<Entry> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < list.size(); index++) {
            String path = "libraries[" + index + "]";
            Map<String, Object> item = map(list.get(index), path, sourceName);
            String id = requiredString(item, "id", path, sourceName);
            if (!ids.add(id)) {
                throw new LibraryException("LIB001", sourceName + " 库 id 重复: " + id);
            }
            String group = requiredString(item, "group", path, sourceName);
            String artifact = requiredString(item, "artifact", path, sourceName);
            String version = requiredString(item, "version", path, sourceName);
            ensureCoordinate(group, "group");
            ensureCoordinate(artifact, "artifact");
            ensureCoordinate(version, "version");
            String sha = requiredString(item, "sha256", path, sourceName);
            ensureSha(sha, path + ".sha256", sourceName);

            String provider = string(item.get("provider"), "server-first").toLowerCase(Locale.ROOT);
            if (!PROVIDERS.contains(provider)) {
                throw new LibraryException("LIB001", sourceName + " " + path
                        + ".provider 只允许 server-first 或 loader-only");
            }
            String probeClass = string(item.get("probe-class"),
                    defaultProbeClass(artifact)).trim();
            if (!probeClass.isEmpty() && !probeClass.matches("[A-Za-z_$][A-Za-z0-9_$.]*")) {
                throw new LibraryException("LIB001", sourceName + " " + path
                        + ".probe-class 不是合法类名: " + probeClass);
            }

            result.add(new Entry(
                    id,
                    group,
                    artifact,
                    version,
                    sha.toLowerCase(Locale.ROOT),
                    bool(item.get("required"), false),
                    string(item.get("module"), "unknown"),
                    provider,
                    probeClass,
                    bool(item.get("bundled"), true)
            ));
        }
        return List.copyOf(result);
    }

    private static String defaultProbeClass(String artifact) {
        return switch (artifact) {
            case "sqlite-jdbc" -> "org.sqlite.JDBC";
            case "mysql-connector-j" -> "com.mysql.cj.jdbc.Driver";
            default -> "";
        };
    }

    private static int parseMaxClassMajor(Object raw, String sourceName) {
        if (raw == null || String.valueOf(raw).isBlank()
                || String.valueOf(raw).equalsIgnoreCase("auto")) {
            return 0;
        }
        int value = integer(raw, 0, "limits.max-class-major", sourceName);
        if (value < 45 || value > 100) {
            throw new LibraryException("LIB001", sourceName
                    + " limits.max-class-major 应在 45–100 之间，实际为 " + value);
        }
        return value;
    }

    private static String validateHttpsRoot(String url, String path, String sourceName) {
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new LibraryException("LIB001", sourceName + " " + path + " 只允许 HTTPS");
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw new LibraryException("LIB001", sourceName + " " + path + " 缺少主机名");
            }
            if (uri.getUserInfo() != null) {
                throw new LibraryException("LIB001", sourceName + " " + path + " 不能包含用户名信息");
            }
            if (uri.getQuery() != null || uri.getFragment() != null) {
                throw new LibraryException("LIB001", sourceName + " " + path + " 只能是仓库根地址");
            }
            if (uri.getPath() != null && uri.getPath().contains("..")) {
                throw new LibraryException("LIB001", sourceName + " " + path + " 路径不能包含 ..");
            }
            String normalized = uri.toString();
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            return normalized;
        } catch (URISyntaxException error) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 不是合法 URL: " + url, error);
        }
    }

    private static void ensureRelative(String value, String path, String sourceName) {
        if (value.isBlank()) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 不能为空");
        }
        if (value.startsWith("/") || value.startsWith("\\") || value.contains("..")) {
            throw new LibraryException("LIB001", sourceName + " " + path
                    + " 必须是数据目录内的相对路径: " + value);
        }
    }

    private static void ensureCoordinate(String value, String field) {
        if (!value.matches("[A-Za-z0-9_.-]+")) {
            throw new LibraryException("LIB001", "库坐标字段 " + field + " 含非法字符: " + value);
        }
    }

    private static void ensureSha(String value, String path, String sourceName) {
        if (!value.matches("[0-9a-fA-F]{64}")) {
            throw new LibraryException("LIB001", sourceName + " " + path
                    + " 必须是 64 位十六进制 SHA-256");
        }
    }

    private static String requiredString(Map<String, Object> map, String key,
                                         String path, String sourceName) {
        Object raw = map.get(key);
        if (raw == null || String.valueOf(raw).isBlank()) {
            throw new LibraryException("LIB001", sourceName + " " + path + "." + key + " 不能为空");
        }
        return String.valueOf(raw).trim();
    }

    private static String string(Object raw, String fallback) {
        return raw == null ? fallback : String.valueOf(raw).trim();
    }

    private static boolean bool(Object raw, boolean fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = String.valueOf(raw).trim();
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new LibraryException("LIB001", "布尔字段值非法: " + raw);
    }

    private static int integer(Object raw, int fallback, String path, String sourceName) {
        if (raw == null) {
            return fallback;
        }
        try {
            return raw instanceof Number number ? number.intValue() : Integer.parseInt(String.valueOf(raw));
        } catch (NumberFormatException error) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 必须是整数", error);
        }
    }

    private static int positiveInt(Object raw, int fallback, String path, String sourceName) {
        int value = integer(raw, fallback, path, sourceName);
        if (value <= 0) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 必须大于 0");
        }
        return value;
    }

    private static long positiveLong(Object raw, long fallback, String path, String sourceName) {
        if (raw == null) {
            return fallback;
        }
        long value;
        try {
            value = raw instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(raw));
        } catch (NumberFormatException error) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 必须是整数", error);
        }
        if (value <= 0) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 必须大于 0");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object raw, String path, String sourceName) {
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> value)) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 必须是映射");
        }
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object raw, String path, String sourceName) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> value)) {
            throw new LibraryException("LIB001", sourceName + " " + path + " 必须是列表");
        }
        return (List<Object>) value;
    }

    String mode() {
        return mode;
    }

    Offline offline() {
        return offline;
    }

    List<Source> sources() {
        return sources;
    }

    List<Entry> entries() {
        return entries;
    }

    Limits limits() {
        return limits;
    }

    /**
     * 把内置默认条目补进当前配置，但不改写外部 libraries.yml。
     *
     * <p>1.2.0 新增 mysql-driver 时，旧服务器上的 libraries.yml 仍是
     * 1.1.x 的单条 SQLite 配置；loader 如果只信外部文件，就会在
     * Paper 线缺少 MySQL 驱动，而 Spigot 线又因 plugin.yml 自带 libraries
     * 能正常下载，形成“同版本不同行为”。这里只在内存中补齐缺失条目，
     * 保留服主对 mode/源/limits 的自定义，并在日志里提示更新。</p>
     */
    LibraryConfig withAdditionalEntries(List<Entry> additional) {
        if (additional.isEmpty()) {
            return this;
        }
        List<Entry> merged = new ArrayList<>(entries);
        merged.addAll(additional);
        return new LibraryConfig(mode, offline, sources, List.copyOf(merged), limits);
    }

    record Offline(String bundle, String sha256) {
    }

    record Source(String id, String url, boolean enabled) {
    }

    record Entry(String id, String group, String artifact, String version,
                 String sha256, boolean required, String module, String provider,
                 String probeClass, boolean bundled) {

        String coordinate() {
            return group + ":" + artifact + ":" + version;
        }

        String groupPath() {
            return group.replace('.', '/');
        }

        String relativePath() {
            return "libs/" + groupPath() + "/" + artifact + "/" + version
                    + "/" + artifact + "-" + version + ".jar";
        }
    }

    record Limits(int connectTimeoutMs, int readTimeoutMs, int totalTimeoutMs,
                  int retries, long maxSingleBytes, long maxTotalBytes, int maxClassMajor) {
    }
}
