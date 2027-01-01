package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionCompiler;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionException;
import cc.wecraft.octant.api.action.ActionLine;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * 技能目录加载器。
 *
 * <p>权威位置是 {@code plugins/Octant/action/skills/*.yml}。每个文件可以写
 * 顶层 {@code skills} 映射，也可以直接写单技能字段。编译失败的技能只记录
 * 诊断，不阻断模块启动；这样服主可以边改 YAML 边用其余技能。</p>
 */
public final class ActionSkillLoader {

    private final JavaPlugin plugin;
    private final ActionCompiler compiler;

    public ActionSkillLoader(JavaPlugin plugin, ActionCompiler compiler) {
        this.plugin = plugin;
        this.compiler = compiler;
    }

    public void reload(SimpleActionService service) {
        Path directory = plugin.getDataFolder().toPath().resolve("action/skills");
        try {
            Files.createDirectories(directory);
        } catch (IOException error) {
            plugin.getLogger().log(Level.WARNING, "无法创建 action/skills 目录", error);
            service.replaceAll(List.of());
            return;
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(directory)) {
            stream.filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException error) {
            plugin.getLogger().log(Level.WARNING, "无法扫描 action/skills 目录", error);
        }
        if (files.isEmpty()) {
            try {
                plugin.saveResource("action/skills/demo.yml", false);
                Path demo = directory.resolve("demo.yml");
                if (Files.exists(demo)) {
                    files.add(demo);
                }
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "无法释放 action/skills/demo.yml", error);
            }
        }

        List<ActionLine> loaded = new ArrayList<>();
        int failed = 0;
        for (Path file : files) {
            failed += loadFile(directory, file, loaded);
        }
        service.replaceAll(loaded);
        plugin.getLogger().info("Action skills loaded: " + loaded.size()
                + " ok, " + failed + " failed");
    }

    private int loadFile(Path directory, Path file, List<ActionLine> loaded) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection skills = yaml.getConfigurationSection("skills");
        String namespace = yaml.getString("namespace", "default");
        String relative = directory.relativize(file).toString().replace('\\', '/');
        Map<String, Integer> lineIndex = YamlLineIndex.index(file);
        int failed = 0;
        if (skills != null) {
            for (String key : skills.getKeys(false)) {
                ConfigurationSection section = skills.getConfigurationSection(key);
                if (section == null) {
                    continue;
                }
                Map<String, Object> document = normalizeSection(section);
                String id = namespace + "/" + key;
                Map<String, Integer> skillLines = YamlLineIndex.forPrefix(lineIndex, "skills." + key);
                failed += compile(id, namespace, relative, document, skillLines, loaded);
            }
            return failed;
        }
        if (yaml.contains("pipeline")) {
            Map<String, Object> document = normalizeSection(yaml);
            String id = namespace + "/" + file.getFileName().toString().replace(".yml", "");
            failed += compile(id, namespace, relative, document, lineIndex, loaded);
        } else {
            plugin.getLogger().warning("Action skill file has no skills/pipeline: " + relative);
        }
        return failed;
    }

    private int compile(
            String id,
            String namespace,
            String source,
            Map<String, Object> document,
            Map<String, Integer> lineIndex,
            List<ActionLine> loaded) {
        try {
            ActionLine line = compiler.compile(
                    new ActionDefinition(id, namespace, source, document, lineIndex));
            loaded.add(line);
            return 0;
        } catch (ActionException error) {
            for (ActionDiagnostic diagnostic : error.diagnostics()) {
                plugin.getLogger().warning("Action skill " + id + " " + diagnostic.format());
            }
            return 1;
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "Action skill " + id + " compile crashed", error);
            return 1;
        }
    }

    private Map<String, Object> normalizeSection(ConfigurationSection section) {
        return normalizeMap(section);
    }

    private Map<String, Object> normalizeMap(ConfigurationSection section) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            values.put(key, normalizeValue(section.get(key)));
        }
        return values;
    }

    private Object normalizeValue(Object value) {
        if (value instanceof ConfigurationSection child) {
            return normalizeMap(child);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), normalizeValue(item)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            for (Object item : list) {
                copy.add(normalizeValue(item));
            }
            return copy;
        }
        return value;
    }
}
