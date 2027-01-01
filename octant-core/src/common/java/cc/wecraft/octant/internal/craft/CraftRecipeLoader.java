package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.craft.Recipe;
import cc.wecraft.octant.api.craft.RecipeLoadReport;
import cc.wecraft.octant.api.item.ItemRef;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 配方目录加载器：把 {@code plugins/Octant/recipes/*.yml} 解析成运行期配方。
 *
 * <p>加载是逐条隔离的：一条配方字段错误只跳过该条，同文件其他配方仍会注册；
 * 只有文件级错误（schema/module/recipes 段缺失）才整文件跳过。重载先移除上一轮
 * 由配置文件注册的配方，业务通过 API 注册的配方不受影响。</p>
 *
 * <p>不做的事：不解析命令、不执行表达式、不读取物品实际 NBT。配方里的物品键
 * 只做 {@link ItemRef} 语法校验，能否真正取到物品由 {@code ItemService} 在结算时决定。</p>
 */
public final class CraftRecipeLoader {

    /** 时长字符串：数值 + ms/s/m/h/t/d。 */
    private static final Pattern DURATION =
            Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)(ms|s|m|h|t|d)$");

    private static final long TICK_MILLIS = 50L;

    private final ConfigService configs;
    private final Logger logger;
    private final Path directory;

    public CraftRecipeLoader(ConfigService configs, Logger logger, Path directory) {
        this.configs = Objects.requireNonNull(configs, "configs");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.directory = Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize();
    }

    public Path directory() {
        return directory;
    }

    /** 重载目录并把结果注册进配方册；目录不存在时只清理旧配置配方。 */
    public RecipeLoadReport reload(SimpleRecipeBook book) {
        Objects.requireNonNull(book, "book");
        int removed = book.removeSourcePrefix(SimpleRecipeBook.SOURCE_CONFIG);
        if (!Files.isDirectory(directory)) {
            return new RecipeLoadReport(0, removed, 0, List.of());
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(directory)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(CraftRecipeLoader::isYaml)
                    .sorted()
                    .toList();
        } catch (IOException error) {
            return new RecipeLoadReport(0, removed, 1,
                    List.of("recipes directory unreadable: " + error.getMessage()));
        }

        int loaded = 0;
        int failed = 0;
        List<String> problems = new ArrayList<>();
        for (Path file : files) {
            String label = file.getFileName().toString();
            Parsed parsed;
            try {
                ConfigFile config = configs.load(file);
                parsed = parseFile(label, config);
            } catch (RuntimeException error) {
                failed++;
                problems.add(label + ": " + message(error));
                continue;
            }
            failed += parsed.failed();
            problems.addAll(parsed.problems());
            for (Recipe recipe : parsed.recipes()) {
                Optional<String> existing = book.source(recipe.id());
                if (existing.isPresent()) {
                    String previous = existing.get();
                    if (!previous.startsWith(SimpleRecipeBook.SOURCE_CONFIG)) {
                        // API 注册优先：配置不能顶替业务运行期注册的配方，否则重载清理会连带删掉它。
                        problems.add(label + "#" + recipe.id()
                                + ": 配方 ID 已被 API 注册，配置覆盖已跳过");
                        continue;
                    }
                    problems.add(label + "#" + recipe.id() + ": 重复配方 ID，覆盖 " + previous);
                }
                book.registerSourced(recipe, SimpleRecipeBook.SOURCE_CONFIG + label);
                loaded++;
            }
        }
        logger.fine("Craft recipes loaded from " + directory + ": files=" + files.size()
                + ", loaded=" + loaded + ", failed=" + failed + ", removed=" + removed);
        return new RecipeLoadReport(loaded, removed, failed, problems);
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString().toLowerCase();
        return name.endsWith(".yml") || name.endsWith(".yaml");
    }

    private Parsed parseFile(String label, ConfigFile file) {
        if (file.schemaVersion() != 1) {
            throw new IllegalArgumentException("schema-version must be 1, got " + file.schemaVersion());
        }
        String module = file.module();
        if (module != null && !"craft".equalsIgnoreCase(module.trim())) {
            throw new IllegalArgumentException("module must be craft, got " + module);
        }
        Map<String, Object> section = file.getSection("recipes");
        if (section.isEmpty()) {
            throw new IllegalArgumentException("recipes section is missing or empty");
        }
        String namespace = text(file.getString("namespace"));
        List<Recipe> recipes = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int failed = 0;
        for (Map.Entry<String, Object> entry : section.entrySet()) {
            String key = entry.getKey();
            try {
                recipes.add(parseRecipe(key, namespace, entry.getValue()));
            } catch (RuntimeException error) {
                failed++;
                problems.add(label + "#" + key + ": " + message(error));
            }
        }
        return new Parsed(List.copyOf(recipes), failed, List.copyOf(problems));
    }

    /**
     * 单条配方解析。
     *
     * <p>键名默认是短 ID；文件声明 {@code namespace} 时拼成 {@code namespace:key}，
     * 键名已含冒号则视为完整 ID，不再重复加前缀。</p>
     */
    private Recipe parseRecipe(String key, String namespace, Object raw) {
        Map<String, Object> map = requireMap(raw, "recipe " + key);
        String id = key.indexOf(':') >= 0 || namespace.isEmpty() ? key : namespace + ":" + key;
        String station = requireText(map.get("station"), "station");
        List<ItemRef> ingredients = items(map.get("ingredients"), "ingredients");
        List<ItemRef> results = items(map.get("results"), "results");
        if (ingredients.isEmpty()) {
            throw new IllegalArgumentException("ingredients must not be empty");
        }
        if (results.isEmpty()) {
            throw new IllegalArgumentException("results must not be empty");
        }
        Recipe.Builder builder = Recipe.builder(id, station)
                .ingredients(ingredients)
                .results(results)
                .durationTicks(durationTicks(map))
                .requiredLevel(intValue(map.get("required-level"), 0, "required-level"))
                .fee(doubleValue(map.get("fee"), 0.0, "fee"))
                .successChance(doubleValue(map.get("success-chance"), 1.0, "success-chance"))
                .experience(intValue(map.get("experience"), 0, "experience"));
        String permission = text(map.get("permission"));
        if (!permission.isEmpty()) {
            builder.permission(permission);
        }
        Object quality = map.get("quality");
        if (quality != null) {
            Map<String, Object> weights = requireMap(quality, "quality");
            if (weights.isEmpty()) {
                throw new IllegalArgumentException("quality must not be empty");
            }
            for (Map.Entry<String, Object> entry : weights.entrySet()) {
                builder.quality(entry.getKey(),
                        doubleValue(entry.getValue(), 0.0, "quality." + entry.getKey()));
            }
        }
        Object qualityResults = map.get("quality-results");
        if (qualityResults != null) {
            Map<String, Object> byQuality = requireMap(qualityResults, "quality-results");
            if (byQuality.isEmpty()) {
                throw new IllegalArgumentException("quality-results must not be empty");
            }
            for (Map.Entry<String, Object> entry : byQuality.entrySet()) {
                List<ItemRef> qualityItems = items(entry.getValue(),
                        "quality-results." + entry.getKey());
                if (qualityItems.isEmpty()) {
                    throw new IllegalArgumentException(
                            "quality-results." + entry.getKey() + " must not be empty");
                }
                builder.qualityResult(entry.getKey(), qualityItems);
            }
        }
        return builder.build();
    }

    private static List<ItemRef> items(Object raw, String field) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException(field + " must be a list");
        }
        List<ItemRef> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String text) {
                result.add(ItemRef.parse(text));
                continue;
            }
            Map<String, Object> map = requireMap(item, field + " item");
            String key = requireText(map.get("item"), field + " item");
            result.add(ItemRef.parse(key, intValue(map.get("amount"), 1, field + " amount")));
        }
        return List.copyOf(result);
    }

    private static long durationTicks(Map<String, Object> map) {
        Object explicit = map.get("duration-ticks");
        if (explicit != null) {
            long ticks = longValue(explicit, "duration-ticks");
            if (ticks < 0) {
                throw new IllegalArgumentException("duration-ticks must be >= 0");
            }
            return ticks;
        }
        Object duration = map.get("duration");
        if (duration == null) {
            return 0;
        }
        if (duration instanceof Number number) {
            return Math.max(0, number.longValue());
        }
        String text = String.valueOf(duration).trim();
        Matcher matcher = DURATION.matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(
                    "duration must use ms/s/m/h/t/d unit (or use duration-ticks), got " + text);
        }
        double amount = Double.parseDouble(matcher.group(1));
        long millis = switch (matcher.group(2)) {
            case "ms" -> Math.round(amount);
            case "s" -> Math.round(amount * 1000);
            case "m" -> Math.round(amount * 60_000);
            case "h" -> Math.round(amount * 3_600_000);
            case "t" -> Math.round(amount * TICK_MILLIS);
            case "d" -> Math.round(amount * 86_400_000);
            default -> throw new IllegalArgumentException("unsupported duration unit: " + text);
        };
        return Math.max(0, Math.round(millis / (double) TICK_MILLIS));
    }

    private static Map<String, Object> requireMap(Object raw, String field) {
        if (!(raw instanceof Map<?, ?> source)) {
            throw new IllegalArgumentException(field + " must be a mapping");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        source.forEach((key, value) -> map.put(String.valueOf(key), value));
        return map;
    }

    private static String requireText(Object raw, String field) {
        String text = text(raw);
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static int intValue(Object raw, int fallback, String field) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(field + " must be an integer, got " + text);
        }
    }

    private static long longValue(Object raw, String field) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        String text = String.valueOf(raw).trim();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(field + " must be an integer, got " + text);
        }
    }

    private static double doubleValue(Object raw, double fallback, String field) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.doubleValue();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(field + " must be a number, got " + text);
        }
    }

    private static String message(Throwable error) {
        Throwable cause = error.getCause() == null ? error : error.getCause();
        String text = cause.getMessage();
        return text == null || text.isBlank() ? cause.getClass().getSimpleName() : text;
    }

    private record Parsed(List<Recipe> recipes, int failed, List<String> problems) {
    }
}
