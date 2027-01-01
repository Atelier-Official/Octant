package cc.wecraft.octant.internal.resourcepack;

import cc.wecraft.octant.api.resourcepack.ModelDataAllocator;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 持久化的 {@code custom_model_data} 编号分配器。
 *
 * <p>编号写入 {@code plugins/Octant/model-data.yml}，每次分配/释放都先落临时文件
 * 再原子替换，避免强退后出现半行 YAML。编号从配置下限开始扫描最小空闲值，
 * 因此释放后重新分配可能复用编号；已有键不会因为重启或范围变化而改变。</p>
 */
public final class SimpleModelDataAllocator implements ModelDataAllocator {

    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern KEY_PATTERN = Pattern.compile("[a-zA-Z0-9_./-]{1,128}");

    private final JavaPlugin plugin;
    private final Path file;
    private final int min;
    private final int max;
    private final Map<String, Integer> allocations = new LinkedHashMap<>();
    private final Set<Integer> used = new java.util.HashSet<>();

    public SimpleModelDataAllocator(JavaPlugin plugin, Path file, int min, int max) {
        this.plugin = plugin;
        this.file = file.toAbsolutePath().normalize();
        validateRange(min, max);
        this.min = min;
        this.max = max;
        load();
    }

    @Override
    public synchronized int allocate(String namespace, String key) {
        return allocate(namespace, key, min, max);
    }

    @Override
    public synchronized int allocate(String namespace, String key, int rangeMin, int rangeMax) {
        validateRange(rangeMin, rangeMax);
        String id = id(namespace, key);
        Integer existing = allocations.get(id);
        if (existing != null) {
            return existing;
        }
        for (long candidate = rangeMin; candidate <= rangeMax; candidate++) {
            int value = (int) candidate;
            if (used.contains(value)) {
                continue;
            }
            allocations.put(id, value);
            used.add(value);
            try {
                save();
                return value;
            } catch (IOException error) {
                allocations.remove(id);
                used.remove(value);
                throw new IllegalStateException("cannot persist model-data allocation: "
                        + error.getMessage(), error);
            }
        }
        throw new IllegalStateException("model-data range exhausted: "
                + rangeMin + ".." + rangeMax);
    }

    @Override
    public synchronized OptionalInt find(String namespace, String key) {
        Integer value = allocations.get(id(namespace, key));
        return value == null ? OptionalInt.empty() : OptionalInt.of(value);
    }

    @Override
    public synchronized boolean release(String namespace, String key) {
        String id = id(namespace, key);
        Integer value = allocations.remove(id);
        if (value == null) {
            return false;
        }
        used.remove(value);
        try {
            save();
            return true;
        } catch (IOException error) {
            allocations.put(id, value);
            used.add(value);
            throw new IllegalStateException("cannot persist model-data release: "
                    + error.getMessage(), error);
        }
    }

    @Override
    public synchronized Map<String, Integer> allocations() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(allocations));
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
            List<Map<?, ?>> entries = yaml.getMapList("allocations");
            for (Map<?, ?> entry : entries) {
                Object key = entry.get("key");
                Object value = entry.get("value");
                if (!(key instanceof String text) || !(value instanceof Number number)) {
                    plugin.getLogger().warning("Ignoring malformed model-data entry: " + entry);
                    continue;
                }
                int id = number.intValue();
                if (id < 0 || !isValidId(text)) {
                    plugin.getLogger().warning("Ignoring invalid model-data value for " + key);
                    continue;
                }
                if (used.contains(id)) {
                    plugin.getLogger().warning("Ignoring duplicate model-data value " + id
                            + " for " + text);
                    continue;
                }
                allocations.put(text, id);
                used.add(id);
            }
            plugin.getLogger().info("Model data allocations loaded: " + allocations.size()
                    + " from " + file);
        } catch (RuntimeException error) {
            allocations.clear();
            used.clear();
            plugin.getLogger().warning("Cannot load model-data allocations from " + file
                    + ": " + error.getMessage());
        }
    }

    private void save() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", 1);
        List<Map<String, Object>> entries = new ArrayList<>(allocations.size());
        for (Map.Entry<String, Integer> entry : allocations.entrySet()) {
            entries.add(Map.of("key", entry.getKey(), "value", entry.getValue()));
        }
        yaml.set("allocations", entries);
        String content = yaml.saveToString();
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String id(String namespace, String key) {
        String ns = namespace == null ? "" : namespace.trim().toLowerCase(Locale.ROOT);
        if (!NAMESPACE_PATTERN.matcher(ns).matches()) {
            throw new IllegalArgumentException("invalid model-data namespace: " + namespace);
        }
        String value = key == null ? "" : key.trim();
        if (!KEY_PATTERN.matcher(value).matches()
                || value.contains("..")
                || value.contains(":")) {
            throw new IllegalArgumentException("invalid model-data key: " + key);
        }
        return ns + ":" + value;
    }

    private static boolean isValidId(String value) {
        if (value == null) {
            return false;
        }
        int separator = value.indexOf(':');
        if (separator <= 0 || separator == value.length() - 1) {
            return false;
        }
        String namespace = value.substring(0, separator);
        String key = value.substring(separator + 1);
        return NAMESPACE_PATTERN.matcher(namespace).matches()
                && KEY_PATTERN.matcher(key).matches()
                && !key.contains("..")
                && key.indexOf(':') < 0;
    }

    private static void validateRange(int min, int max) {
        if (min < 0) {
            throw new IllegalArgumentException("model-data min must be >= 0");
        }
        if (max < min) {
            throw new IllegalArgumentException("model-data max must be >= min");
        }
    }
}
