package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ConfigException;
import cc.wecraft.octant.api.ConfigFile;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YAML 配置快照。
 *
 * <p>构造时把 YamlConfiguration 的顶层键复制成不可变集合；所有读取都基于
 * 这份快照，不在读取时重新解析文件。类型错误抛出 {@link ConfigException}，
 * 由模块或命令层转成诊断。</p>
 */
public final class SimpleConfigFile implements ConfigFile {

    private static final Pattern DURATION =
            Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)(ms|s|m|h|t|d)$");

    private final String name;
    private final Path path;
    private final YamlConfiguration yaml;
    private final Set<String> keys;

    public SimpleConfigFile(String name, Path path, YamlConfiguration yaml) {
        this.name = name;
        this.path = path;
        this.yaml = yaml;
        this.keys = Collections.unmodifiableSet(new HashSet<>(yaml.getKeys(false)));
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Path path() {
        return path;
    }

    @Override
    public int schemaVersion() {
        return getInt("schema-version", 0);
    }

    @Override
    public String module() {
        return getString("module");
    }

    @Override
    public boolean has(String key) {
        return yaml.contains(key, true);
    }

    @Override
    public String getString(String key) {
        Object raw = yaml.get(key);
        return raw instanceof String value ? value : null;
    }

    @Override
    public String getString(String key, String fallback) {
        String value = getString(key);
        return value == null ? fallback : value;
    }

    @Override
    public int getInt(String key, int fallback) {
        Object raw = raw(key);
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        throw wrongType(key, "int", raw);
    }

    @Override
    public long getLong(String key, long fallback) {
        Object raw = raw(key);
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.longValue();
        }
        throw wrongType(key, "long", raw);
    }

    @Override
    public double getDouble(String key, double fallback) {
        Object raw = raw(key);
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.doubleValue();
        }
        throw wrongType(key, "double", raw);
    }

    @Override
    public boolean getBoolean(String key, boolean fallback) {
        Object raw = raw(key);
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Boolean value) {
            return value;
        }
        throw wrongType(key, "boolean", raw);
    }

    @Override
    public Duration getDuration(String key, Duration fallback) {
        Object raw = raw(key);
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof String value)) {
            throw wrongType(key, "duration string", raw);
        }
        Matcher matcher = DURATION.matcher(value.trim());
        if (!matcher.matches()) {
            throw new ConfigException(name, key,
                    "duration must use ms/s/m/h/t/d unit, got: " + value);
        }
        double amount = Double.parseDouble(matcher.group(1));
        return switch (matcher.group(2)) {
            case "ms" -> Duration.ofMillis(Math.round(amount));
            case "s" -> Duration.ofMillis(Math.round(amount * 1000));
            case "m" -> Duration.ofMillis(Math.round(amount * 60_000));
            case "h" -> Duration.ofMillis(Math.round(amount * 3_600_000));
            case "t" -> Duration.ofMillis(Math.round(amount * 50));
            case "d" -> Duration.ofMillis(Math.round(amount * 86_400_000));
            default -> throw new ConfigException(name, key, "unsupported duration unit: " + value);
        };
    }

    @Override
    public List<String> getStringList(String key) {
        Object raw = raw(key);
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        throw wrongType(key, "list", raw);
    }

    @Override
    public Map<String, Object> getSection(String key) {
        Object raw = raw(key);
        if (raw == null) {
            return Map.of();
        }
        if (raw instanceof ConfigurationSection || raw instanceof Map<?, ?>) {
            Object plain = toPlain(raw);
            @SuppressWarnings("unchecked")
            Map<String, Object> values = (Map<String, Object>) plain;
            return Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
        throw wrongType(key, "mapping", raw);
    }

    @Override
    public List<Map<String, Object>> getMapList(String key) {
        Object raw = raw(key);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw wrongType(key, "list of mappings", raw);
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof ConfigurationSection) && !(item instanceof Map<?, ?>)) {
                String actual = item == null ? "null" : item.getClass().getSimpleName();
                throw new ConfigException(name, key, "list item must be a mapping, got " + actual);
            }
            Object plain = toPlain(item);
            @SuppressWarnings("unchecked")
            Map<String, Object> values = (Map<String, Object>) plain;
            result.add(Collections.unmodifiableMap(new LinkedHashMap<>(values)));
        }
        return List.copyOf(result);
    }

    /**
     * 把 Bukkit 的 section / list 递归转成 Map / List 纯值。
     *
     * <p>YAML 列表项默认返回 {@link ConfigurationSection} 而不是 Map，调用方直接
     * 取值会踩类型问题；统一在这里收口一次。</p>
     */
    private static Object toPlain(Object value) {
        if (value instanceof ConfigurationSection section) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (String child : section.getKeys(false)) {
                map.put(child, toPlain(section.get(child)));
            }
            return map;
        }
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> map = new LinkedHashMap<>();
            source.forEach((key, child) -> map.put(String.valueOf(key), toPlain(child)));
            return map;
        }
        if (value instanceof List<?> source) {
            List<Object> list = new ArrayList<>(source.size());
            for (Object child : source) {
                list.add(toPlain(child));
            }
            return list;
        }
        return value;
    }

    @Override
    public Set<String> keys() {
        return keys;
    }

    private Object raw(String key) {
        return yaml.get(key);
    }

    private ConfigException wrongType(String key, String expected, Object actual) {
        return new ConfigException(name, key,
                "expected " + expected + ", got " + actual.getClass().getSimpleName() + ": " + actual);
    }
}
