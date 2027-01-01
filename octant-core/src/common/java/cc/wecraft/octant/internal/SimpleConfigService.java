package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ConfigException;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 配置服务默认实现。
 *
 * <p>只加载 YAML，不自动扫描目录；模块显式调用 {@link #load(String)}，这样
 * 加载顺序与失败归属可控。reload 先在临时表构建新快照，全部成功后才替换，
 * 避免一半文件新、一半文件旧。</p>
 */
public final class SimpleConfigService implements ConfigService {

    private final Plugin plugin;
    private final Path root;
    private final Map<String, Path> paths = new LinkedHashMap<>();
    private final Map<String, ConfigFile> loaded = new LinkedHashMap<>();

    public SimpleConfigService(Plugin plugin, Path root) {
        this.plugin = plugin;
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public ConfigFile load(String relativePath) {
        return load(resolve(relativePath));
    }

    @Override
    public ConfigFile load(Path path) {
        Path absolute = path.isAbsolute() ? path.normalize() : root.resolve(path).normalize();
        String name = nameOf(absolute);
        ConfigFile file = read(name, absolute);
        paths.put(name, absolute);
        loaded.put(name, file);
        return file;
    }

    @Override
    public ConfigFile get(String name) {
        return loaded.get(normalizeName(name));
    }

    @Override
    public boolean isLoaded(String name) {
        return loaded.containsKey(normalizeName(name));
    }

    /**
     * 诊断用：当前已加载的配置名（按首次加载顺序），返回不可变副本。
     * 不属于 {@code ConfigService} 公开契约，仅内核诊断/脱敏包使用。
     */
    public java.util.List<String> loadedNames() {
        return java.util.List.copyOf(loaded.keySet());
    }

    @Override
    public void reload() {
        Map<String, ConfigFile> next = new LinkedHashMap<>();
        java.util.List<String> vanishedRecipes = new java.util.ArrayList<>();

        for (Map.Entry<String, Path> entry : paths.entrySet()) {
            if (!Files.isRegularFile(entry.getValue()) && isRecipeConfig(entry.getKey())) {
                // 配方目录由服主增删文件：已删除的配方文件视为移除该配置，不阻断整次重载。
                vanishedRecipes.add(entry.getKey());
                continue;
            }

            next.put(entry.getKey(), read(entry.getKey(), entry.getValue()));
        }

        loaded.clear();
        loaded.putAll(next);
        vanishedRecipes.forEach(paths::remove);
    }

    private static boolean isRecipeConfig(String name) {
        return name.startsWith("recipes/");
    }


    @Override
    public void saveDefault(String resourcePath, String targetName) {
        Path target = root.resolve(targetName).normalize();
        if (Files.exists(target)) {
            return;
        }
        try (InputStream stream = plugin.getResource(resourcePath)) {
            if (stream == null) {
                throw new ConfigException(resourcePath, null, "default resource not found in jar");
            }
            Files.createDirectories(target.getParent());
            Files.copy(stream, target);
        } catch (IOException error) {
            throw new ConfigException(targetName, null, "failed to save default", error);
        }
    }

    private ConfigFile read(String name, Path path) {
        if (!Files.isRegularFile(path)) {
            throw new ConfigException(name, null, "config file not found: " + path);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(path.toFile());
        return new SimpleConfigFile(name, path, yaml);
    }

    private Path resolve(String relativePath) {
        String value = relativePath;
        if (!value.endsWith(".yml") && !value.endsWith(".yaml")) {
            value = value + ".yml";
        }
        return root.resolve(value).normalize();
    }

    private String nameOf(Path path) {
        Path relative = root.relativize(path.toAbsolutePath().normalize());
        String value = relative.toString().replace('\\', '/');
        if (value.endsWith(".yml")) {
            value = value.substring(0, value.length() - 4);
        } else if (value.endsWith(".yaml")) {
            value = value.substring(0, value.length() - 5);
        }
        return value;
    }

    private String normalizeName(String name) {
        String value = name.replace('\\', '/');
        if (value.endsWith(".yml")) {
            value = value.substring(0, value.length() - 4);
        } else if (value.endsWith(".yaml")) {
            value = value.substring(0, value.length() - 5);
        }
        return value;
    }
}
