package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationService;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * 时间线目录加载器：{@code plugins/Octant/animations/*.yml}。
 *
 * <p>每份文件可声明顶层 {@code animations} 映射；动画键未带命名空间时补
 * {@code octant:}。单条动画失败只记录诊断，不阻断模块与其他动画加载。目录
 * 不存在或没有 {@code *.yml} 文件时由插件释放随包 {@code animations/demo.yml}。</p>
 */
public final class AnimationYamlLoader {

    private static final Set<String> TOP_LEVEL = Set.of("schema-version", "module", "animations");
    private static final Set<String> ANIMATION_KEYS =
            Set.of("duration-ticks", "loop", "priority", "tracks");
    private static final Set<String> KEYFRAME_KEYS = Set.of("tick", "value", "easing");

    private final Plugin plugin;

    public AnimationYamlLoader(Plugin plugin) {
        this.plugin = plugin;
    }

    /** 加载结果：成功/失败计数与逐条诊断文本。 */
    public record LoadReport(int loaded, int failed, List<String> messages) {
        public LoadReport {
            messages = List.copyOf(messages);
        }
    }

    public LoadReport load(Path directory, AnimationService service) {
        Path root = directory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException error) {
            return new LoadReport(0, 1, List.of("无法创建 " + root + "：" + error.getMessage()));
        }
        List<Path> files = listFiles(root);
        if (files.isEmpty() && plugin != null) {
            try {
                plugin.saveResource("animations/demo.yml", false);
            } catch (RuntimeException error) {
                return new LoadReport(0, 1, List.of("无法释放 animations/demo.yml："
                        + error.getMessage()));
            }
            files = listFiles(root);
        }
        int loaded = 0;
        int failed = 0;
        List<String> messages = new ArrayList<>();
        for (Path file : files) {
            FileResult result = loadFile(root, file, service);
            loaded += result.loaded();
            failed += result.failed();
            messages.addAll(result.messages());
        }
        return new LoadReport(loaded, failed, messages);
    }

    private List<Path> listFiles(Path root) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(root)) {
            stream.filter(path -> Files.isRegularFile(path))
                    .filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException error) {
            plugin.getLogger().log(Level.WARNING, "无法扫描 animations 目录", error);
        }
        return files;
    }

    private FileResult loadFile(Path root, Path file, AnimationService service) {
        String relative = root.relativize(file).toString().replace('\\', '/');
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        List<String> messages = new ArrayList<>();
        for (String key : yaml.getKeys(false)) {
            if (!TOP_LEVEL.contains(key)) {
                messages.add(relative + ": 未知顶层键 " + key);
            }
        }
        Object schema = yaml.get("schema-version");
        if (!(schema instanceof Number number) || number.intValue() != 1) {
            messages.add(relative + ": schema-version 必须为 1");
        }
        if (yaml.contains("module") && !"animation".equals(yaml.getString("module"))) {
            messages.add(relative + ": module 必须为 animation");
        }
        if (!messages.isEmpty()) {
            return new FileResult(0, 1, messages);
        }
        ConfigurationSection animations = yaml.getConfigurationSection("animations");
        if (animations == null) {
            return new FileResult(0, 1, List.of(relative + ": 缺少 animations 映射"));
        }
        int loaded = 0;
        int failed = 0;
        for (String rawKey : animations.getKeys(false)) {
            String id = canonicalId(rawKey);
            String prefix = relative + "#" + rawKey;
            try {
                AnimationDefinition definition = parseAnimation(id, animations.getConfigurationSection(rawKey), prefix);
                service.register(definition);
                loaded++;
            } catch (IllegalArgumentException | AnimationException error) {
                failed++;
                messages.add(prefix + ": " + error.getMessage());
            }
        }
        return new FileResult(loaded, failed, messages);
    }

    private AnimationDefinition parseAnimation(String id, ConfigurationSection section, String prefix) {
        if (section == null) {
            throw new IllegalArgumentException(prefix + ": 动画条目必须是映射");
        }
        for (String key : section.getKeys(false)) {
            if (!ANIMATION_KEYS.contains(key)) {
                throw new IllegalArgumentException(prefix + ": 未知键 " + key);
            }
        }
        Object durationRaw = section.get("duration-ticks");
        if (!(durationRaw instanceof Number number)) {
            throw new IllegalArgumentException(prefix + ": duration-ticks 必须是整数");
        }
        long duration = requireWholeLong(number, prefix + ".duration-ticks");
        boolean loop = false;
        if (section.contains("loop")) {
            Object loopRaw = section.get("loop");
            if (!(loopRaw instanceof Boolean value)) {
                throw new IllegalArgumentException(prefix + ": loop 必须是布尔值");
            }
            loop = value;
        }
        int priority = 0;
        if (section.contains("priority")) {
            Object priorityRaw = section.get("priority");
            if (!(priorityRaw instanceof Number value)) {
                throw new IllegalArgumentException(prefix + ": priority 必须是整数");
            }
            long parsed = requireWholeLong(value, prefix + ".priority");
            if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(prefix + ": priority 超出 int 范围");
            }
            priority = (int) parsed;
        }
        ConfigurationSection tracksSection = section.getConfigurationSection("tracks");
        if (tracksSection == null) {
            throw new IllegalArgumentException(prefix + ": 缺少 tracks 映射");
        }
        List<AnimationTrack> tracks = new ArrayList<>();
        for (String trackName : tracksSection.getKeys(false)) {
            String trackPrefix = prefix + ".tracks." + trackName;
            List<?> rawKeyframes = tracksSection.getList(trackName);
            if (rawKeyframes == null || rawKeyframes.isEmpty()) {
                throw new IllegalArgumentException(trackPrefix + ": 至少需要一个关键帧");
            }
            List<AnimationKeyframe> keyframes = new ArrayList<>();
            for (int index = 0; index < rawKeyframes.size(); index++) {
                Map<String, Object> frame = asMap(rawKeyframes.get(index),
                        trackPrefix + "[" + index + "]");
                keyframes.add(parseKeyframe(frame, trackPrefix + "[" + index + "]"));
            }
            tracks.add(new AnimationTrack(trackName, keyframes));
        }
        return new AnimationDefinition(id, duration, loop, priority, tracks);
    }

    private AnimationKeyframe parseKeyframe(Map<String, Object> frame, String prefix) {
        for (String key : frame.keySet()) {
            if (!KEYFRAME_KEYS.contains(key)) {
                throw new IllegalArgumentException(prefix + ": 未知键 " + key);
            }
        }
        Object tickRaw = frame.get("tick");
        if (!(tickRaw instanceof Number tickNumber)) {
            throw new IllegalArgumentException(prefix + ": 缺少整数 tick");
        }
        long tick = requireWholeLong(tickNumber, prefix + ".tick");
        Object valueRaw = frame.get("value");
        if (!(valueRaw instanceof Number valueNumber) || !Double.isFinite(valueNumber.doubleValue())) {
            throw new IllegalArgumentException(prefix + ": 缺少有限数值 value");
        }
        Easing easing = Easing.LINEAR;
        if (frame.containsKey("easing")) {
            Object easingRaw = frame.get("easing");
            if (!(easingRaw instanceof CharSequence text)) {
                throw new IllegalArgumentException(prefix + ": easing 必须是字符串");
            }
            easing = Easing.parse(text.toString());
        }
        return new AnimationKeyframe(tick, valueNumber.doubleValue(), easing);
    }

    private static long requireWholeLong(Number number, String field) {
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.rint(value)
                || value < Long.MIN_VALUE || value > Long.MAX_VALUE) {
            throw new IllegalArgumentException(field + " 必须是整数，实际 " + number);
        }
        return number.longValue();
    }

    private static Map<String, Object> asMap(Object raw, String prefix) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        if (raw instanceof ConfigurationSection section) {
            for (String key : section.getKeys(false)) {
                result.put(key, section.get(key));
            }
            return result;
        }
        throw new IllegalArgumentException(prefix + ": 关键帧必须是映射（tick/value/easing）");
    }

    private static String canonicalId(String rawKey) {
        String value = rawKey == null ? "" : rawKey.trim().toLowerCase(Locale.ROOT);
        return value.indexOf(':') >= 0 ? value : "octant:" + value;
    }

    private record FileResult(int loaded, int failed, List<String> messages) {
    }
}
