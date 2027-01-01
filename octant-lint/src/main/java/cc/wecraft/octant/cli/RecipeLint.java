package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.item.ItemRef;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 离线校验 {@code recipes/*.yml}（炼制配方目录）。
 *
 * <p>逐字段对齐运行期 {@code CraftRecipeLoader} 的解析与 {@code Recipe} 构造约束：
 * 文件头、配方映射、材料/产物（字符串或 {@code {item, amount}}）、时长、等级、
 * 费用、成功率、经验、品质权重与 {@code quality-results} 档位引用；并检查同一
 * 配方 ID 跨文件重复。非法字段按配方隔离继续检查，避免一处错误掩盖后续配方。</p>
 */
final class RecipeLint {

    private static final Pattern DURATION =
            Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)(ms|s|m|h|t|d)$");
    private static final Set<String> TOP_KEYS = Set.of("schema-version", "module", "namespace", "recipes");
    private static final Set<String> RECIPE_KEYS = Set.of(
            "station", "ingredients", "results", "duration", "duration-ticks",
            "required-level", "fee", "success-chance", "experience", "permission",
            "quality", "quality-results");
    private static final Set<String> ITEM_KEYS = Set.of("item", "amount");

    private RecipeLint() {
    }

    record Result(int filesScanned, int recipesLoaded, List<LintIssue> issues,
                  Set<String> customItems, Set<String> customNamespaces) {
    }

    static Result load(Path root) {
        Path directory = root.resolve("recipes");
        if (!Files.isDirectory(directory)) {
            return new Result(0, 0, List.of(), Set.of(), Set.of());
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(directory)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(RecipeLint::isYaml)
                    .sorted()
                    .toList();
        } catch (IOException error) {
            return new Result(0, 0, List.of(LintIssue.error("LINT_IO", "recipes", "", 0,
                    "无法读取 recipes 目录：" + error.getMessage(), "检查目录权限与路径")), Set.of(), Set.of());
        }
        List<LintIssue> issues = new ArrayList<>();
        Map<String, String> definedAt = new LinkedHashMap<>();
        Set<String> customItems = new LinkedHashSet<>();
        Set<String> customNamespaces = new LinkedHashSet<>();
        int loaded = 0;
        for (Path file : files) {
            String rel = "recipes/" + file.getFileName();
            loaded += lintFile(file, rel, definedAt, issues, customItems, customNamespaces);
        }
        return new Result(files.size(), loaded, List.copyOf(issues),
                Set.copyOf(customItems), Set.copyOf(customNamespaces));
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".yml") || name.endsWith(".yaml");
    }

    private static int lintFile(Path file, String rel, Map<String, String> definedAt,
                                List<LintIssue> issues, Set<String> customItems, Set<String> customNamespaces) {
        YamlDocument doc = YamlDocument.load(file, rel);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return 0;
        }
        Map<String, Object> root = doc.root();
        for (String key : root.keySet()) {
            if (!TOP_KEYS.contains(key)) {
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, key, doc.lineOf(key),
                        "未知顶层键 `" + key + "`（配方加载器会忽略）",
                        "允许的键：" + String.join(", ", TOP_KEYS.stream().sorted().toList())));
            }
        }
        Object schema = root.get("schema-version");
        if (!(schema instanceof Number number) || number.doubleValue() != 1.0d
                || !Double.isFinite(number.doubleValue())) {
            issues.add(LintIssue.error("LINT_HEADER", rel, "schema-version", doc.lineOf("schema-version"),
                    "schema-version 必须为 1，实际为 " + ConfigLint.describe(schema)));
        }
        Object module = root.get("module");
        if (module != null) {
            if (!(module instanceof String text)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "module", doc.lineOf("module"),
                        "module 必须是字符串 `craft`，实际为 " + ConfigLint.describe(module)));
            } else if (!"craft".equalsIgnoreCase(text.trim())) {
                issues.add(LintIssue.error("LINT_HEADER", rel, "module", doc.lineOf("module"),
                        "module 必须为 `craft`，实际为 " + ConfigLint.describe(module)));
            }
        }
        String namespace = "";
        if (root.containsKey("namespace")) {
            Object raw = root.get("namespace");
            if (!(raw instanceof String text)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, "namespace", doc.lineOf("namespace"),
                        "namespace 必须是字符串，实际为 " + ConfigLint.describe(raw)));
            } else {
                namespace = text.trim();
            }
        }
        Object recipesRaw = root.get("recipes");
        if (recipesRaw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, "recipes", doc.lineOf("recipes"),
                    "缺少 recipes 映射", "在 recipes: 下声明至少一张配方"));
            return 0;
        }
        if (!(recipesRaw instanceof Map<?, ?> recipes) || recipes.isEmpty()) {
            issues.add(LintIssue.error(recipesRaw instanceof Map<?, ?> ? "LINT_MISSING_FIELD" : "LINT_TYPE",
                    rel, "recipes", doc.lineOf("recipes"),
                    recipesRaw instanceof Map<?, ?> ? "recipes 映射为空，没有任何配方"
                            : "recipes 必须是映射（配方键: 配方定义）"));
            return 0;
        }
        int loaded = 0;
        for (Map.Entry<?, ?> entry : recipes.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String prefix = "recipes." + key;
            int line = doc.lineOf(prefix);
            if (key.isBlank()) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, prefix, line,
                        "配方键不能为空"));
                continue;
            }
            String id = key.indexOf(':') >= 0 || namespace.isEmpty() ? key : namespace + ":" + key;
            List<LintIssue> own = new ArrayList<>();
            int before = own.size();
            if (!(entry.getValue() instanceof Map<?, ?> rawRecipe)) {
                own.add(LintIssue.error("LINT_TYPE", rel, prefix, line,
                        "配方定义必须是映射（station/ingredients/results/...）"));
            } else {
                String first = definedAt.putIfAbsent(id, rel + ":" + line);
                if (first != null) {
                    own.add(LintIssue.error("LINT_DUPLICATE_ID", rel, prefix, line,
                            "配方 ID `" + id + "` 重复（首次定义在 " + first + "）",
                            "同一命名空间下配方键必须唯一，跨文件也会冲突"));
                }
                lintRecipe(doc, rel, prefix, rawRecipe, own, customItems, customNamespaces);
            }
            issues.addAll(own);
            if (own.size() == before) {
                loaded++;
            }
        }
        return loaded;
    }

    private static void lintRecipe(YamlDocument doc, String rel, String prefix, Map<?, ?> rawRecipe,
                                   List<LintIssue> issues, Set<String> customItems, Set<String> customNamespaces) {
        Map<String, Object> recipe = new LinkedHashMap<>();
        rawRecipe.forEach((key, value) -> recipe.put(String.valueOf(key), value));
        for (String field : recipe.keySet()) {
            if (!RECIPE_KEYS.contains(field)) {
                String path = prefix + "." + field;
                issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, path, doc.lineOf(path),
                        "未知配方向量 `" + field + "`（配方加载器会忽略）",
                        "允许的键：" + String.join(", ", RECIPE_KEYS.stream().sorted().toList())));
            }
        }
        checkStation(doc, rel, prefix, recipe, issues);
        checkItemList(doc, rel, prefix + ".ingredients", "ingredients", recipe.get("ingredients"),
                issues, customItems, customNamespaces);
        checkItemList(doc, rel, prefix + ".results", "results", recipe.get("results"),
                issues, customItems, customNamespaces);
        checkDuration(doc, rel, prefix, recipe, issues);
        Integer level = readInt(doc, rel, prefix + ".required-level", recipe.get("required-level"), 0, issues);
        if (level != null && level < 0) {
            issues.add(LintIssue.error("LINT_RANGE", rel, prefix + ".required-level",
                    doc.lineOf(prefix + ".required-level"), "required-level 不能为负数，实际为 " + level));
        }
        Double fee = readDouble(doc, rel, prefix + ".fee", recipe.get("fee"), 0.0d, issues);
        if (fee != null && (!Double.isFinite(fee) || fee < 0.0d)) {
            issues.add(LintIssue.error("LINT_RANGE", rel, prefix + ".fee",
                    doc.lineOf(prefix + ".fee"), "fee 必须是有限的非负数，实际为 " + fee));
        }
        Double chance = readDouble(doc, rel, prefix + ".success-chance", recipe.get("success-chance"), 1.0d, issues);
        if (chance != null && (!Double.isFinite(chance) || chance < 0.0d || chance > 1.0d)) {
            issues.add(LintIssue.error("LINT_RANGE", rel, prefix + ".success-chance",
                    doc.lineOf(prefix + ".success-chance"),
                    "success-chance 必须在 0..1 之间，实际为 " + chance));
        }
        Integer experience = readInt(doc, rel, prefix + ".experience", recipe.get("experience"), 0, issues);
        if (experience != null && experience < 0) {
            issues.add(LintIssue.error("LINT_RANGE", rel, prefix + ".experience",
                    doc.lineOf(prefix + ".experience"), "experience 不能为负数，实际为 " + experience));
        }
        if (recipe.containsKey("permission")) {
            Object permission = recipe.get("permission");
            if (!(permission instanceof String)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, prefix + ".permission",
                        doc.lineOf(prefix + ".permission"),
                        "permission 必须是字符串，实际为 " + ConfigLint.describe(permission)));
            }
        }
        Set<String> tiers = checkQuality(doc, rel, prefix, recipe.get("quality"), issues);
        checkQualityResults(doc, rel, prefix, recipe.get("quality-results"), tiers, issues,
                customItems, customNamespaces);
    }

    private static void checkStation(YamlDocument doc, String rel, String prefix,
                                     Map<String, Object> recipe, List<LintIssue> issues) {
        String path = prefix + ".station";
        Object raw = recipe.get("station");
        if (raw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, path, doc.lineOf(path),
                    "缺少 station（工位 ID）", "填写工位资源位置，例如 reference:forge"));
        } else if (!(raw instanceof String text)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                    "station 必须是字符串，实际为 " + ConfigLint.describe(raw)));
        } else if (text.isBlank()) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, path, doc.lineOf(path),
                    "station 不能为空", "填写工位资源位置，例如 reference:forge"));
        }
    }

    private static void checkItemList(YamlDocument doc, String rel, String base, String field, Object raw,
                                      List<LintIssue> issues, Set<String> customItems,
                                      Set<String> customNamespaces) {
        if (raw == null) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, base, doc.lineOf(base),
                    "缺少 " + field, "补充至少一项物品（字符串或 {item, amount} 映射）"));
            return;
        }
        if (!(raw instanceof List<?> list)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, base, doc.lineOf(base),
                    field + " 必须是列表，实际为 " + ConfigLint.describe(raw)));
            return;
        }
        if (list.isEmpty()) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, base, doc.lineOf(base),
                    field + " 不能为空列表"));
            return;
        }
        for (int index = 0; index < list.size(); index++) {
            String path = base + "[" + index + "]";
            Object entry = list.get(index);
            if (entry instanceof String key) {
                checkItemKey(doc, rel, path, key, 1, issues, customItems, customNamespaces);
            } else if (entry instanceof Map<?, ?> rawItem) {
                Map<String, Object> item = new LinkedHashMap<>();
                rawItem.forEach((key, value) -> item.put(String.valueOf(key), value));
                for (String key : item.keySet()) {
                    if (!ITEM_KEYS.contains(key)) {
                        String itemPath = path + "." + key;
                        issues.add(LintIssue.warning("LINT_IGNORED_KEY", rel, itemPath, doc.lineOf(itemPath),
                                "未知物品字段 `" + key + "`（配方加载器会忽略）",
                                "允许的字段：item, amount"));
                    }
                }
                Object itemRaw = item.get("item");
                String itemPath = path + ".item";
                if (itemRaw == null) {
                    issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, itemPath, doc.lineOf(path),
                            "物品映射缺少 item 字段", "例如 {item: minecraft:iron_ingot, amount: 4}"));
                    continue;
                }
                if (!(itemRaw instanceof String key)) {
                    issues.add(LintIssue.error("LINT_TYPE", rel, itemPath, doc.lineOf(itemPath),
                            "item 必须是字符串，实际为 " + ConfigLint.describe(itemRaw)));
                    continue;
                }
                int amount = 1;
                if (item.containsKey("amount")) {
                    String amountPath = path + ".amount";
                    Integer parsed = readInt(doc, rel, amountPath, item.get("amount"), 1, issues);
                    if (parsed != null) {
                        amount = parsed;
                        if (parsed < 1) {
                            issues.add(LintIssue.error("LINT_RANGE", rel, amountPath, doc.lineOf(amountPath),
                                    "amount 必须 >= 1，实际为 " + parsed));
                        }
                    }
                }
                checkItemKey(doc, rel, itemPath, key, amount, issues, customItems, customNamespaces);
            } else {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        field + " 元素必须是物品键字符串或 {item, amount} 映射，实际为 "
                                + ConfigLint.describe(entry)));
            }
        }
    }

    private static void checkItemKey(YamlDocument doc, String rel, String path, String rawKey, int amount,
                                     List<LintIssue> issues, Set<String> customItems,
                                     Set<String> customNamespaces) {
        if (rawKey == null || rawKey.isBlank()) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                    "物品键不能为空", "使用 namespace:id 或原版物品 ID，例如 minecraft:iron_ingot"));
            return;
        }
        ItemRef ref;
        try {
            ref = ItemRef.parse(rawKey, amount);
        } catch (IllegalArgumentException error) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                    "物品键非法：" + rawKey + "（" + error.getMessage() + "）",
                    "使用 namespace:id 或原版物品 ID，例如 reference:star_essence"));
            return;
        }
        if (isCustomKey(ref.key())) {
            customItems.add(ref.key());
            customNamespaces.add(namespaceOf(ref.key()));
        }
    }

    private static void checkDuration(YamlDocument doc, String rel, String prefix,
                                      Map<String, Object> recipe, List<LintIssue> issues) {
        if (recipe.containsKey("duration-ticks")) {
            String path = prefix + ".duration-ticks";
            Long ticks = readLong(doc, rel, path, recipe.get("duration-ticks"), 0L, issues);
            if (ticks != null && ticks < 0L) {
                issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                        "duration-ticks 不能为负数，实际为 " + ticks));
            }
            return;
        }
        Object raw = recipe.get("duration");
        if (raw == null) {
            return;
        }
        String path = prefix + ".duration";
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "duration 使用数字时必须是整数 tick，实际为 " + ConfigLint.describe(raw)));
            } else if (value < 0.0d) {
                issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                        "duration 不能为负数，实际为 " + ConfigLint.describe(raw)));
            }
            return;
        }
        if (!(raw instanceof String text)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                    "duration 必须是时长字符串或 tick 数字，实际为 " + ConfigLint.describe(raw)));
            return;
        }
        Matcher matcher = DURATION.matcher(text.trim());
        if (!matcher.matches()) {
            issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                    "duration 必须为 <数值><ms|s|m|h|t|d>，实际为 " + ConfigLint.describe(raw),
                    "例如 12s、6s、10t，或改用 duration-ticks: 120"));
        }
    }

    private static Set<String> checkQuality(YamlDocument doc, String rel, String prefix, Object raw,
                                            List<LintIssue> issues) {
        Set<String> tiers = new LinkedHashSet<>();
        if (raw == null) {
            tiers.add("normal");
            return tiers;
        }
        String base = prefix + ".quality";
        if (!(raw instanceof Map<?, ?> map)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, base, doc.lineOf(base),
                    "quality 必须是映射（品质: 权重），实际为 " + ConfigLint.describe(raw)));
            tiers.add("normal");
            return tiers;
        }
        if (map.isEmpty()) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, base, doc.lineOf(base), "quality 不能为空"));
            tiers.add("normal");
            return tiers;
        }
        double sum = 0.0d;
        boolean allValid = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String tier = String.valueOf(entry.getKey());
            String path = base + "." + tier;
            if (tier.isBlank()) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                        "品质名称不能为空"));
                allValid = false;
                continue;
            }
            tiers.add(tier);
            Double weight = readDouble(doc, rel, path, entry.getValue(), 0.0d, issues);
            if (weight == null) {
                allValid = false;
                continue;
            }
            if (!Double.isFinite(weight) || weight < 0.0d) {
                issues.add(LintIssue.error("LINT_RANGE", rel, path, doc.lineOf(path),
                        "品质权重必须是有限的非负数，实际为 " + weight));
                allValid = false;
            } else {
                sum += weight;
            }
        }
        if (allValid && sum <= 0.0d) {
            issues.add(LintIssue.error("LINT_RANGE", rel, base, doc.lineOf(base),
                    "品质权重之和必须大于 0"));
        }
        return tiers;
    }

    private static void checkQualityResults(YamlDocument doc, String rel, String prefix, Object raw,
                                           Set<String> tiers, List<LintIssue> issues,
                                           Set<String> customItems, Set<String> customNamespaces) {
        if (raw == null) {
            return;
        }
        String base = prefix + ".quality-results";
        if (!(raw instanceof Map<?, ?> map)) {
            issues.add(LintIssue.error("LINT_TYPE", rel, base, doc.lineOf(base),
                    "quality-results 必须是映射（品质: 物品列表），实际为 " + ConfigLint.describe(raw)));
            return;
        }
        if (map.isEmpty()) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", rel, base, doc.lineOf(base),
                    "quality-results 不能为空"));
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String tier = String.valueOf(entry.getKey());
            String path = base + "." + tier;
            if (!tiers.contains(tier)) {
                issues.add(LintIssue.error("LINT_INVALID_VALUE", rel, path, doc.lineOf(path),
                        "quality-results 引用了未在 quality 中声明的品质档位 `" + tier + "`",
                        "已声明档位：" + String.join(", ", tiers)));
            }
            checkItemList(doc, rel, path, "quality-results." + tier, entry.getValue(),
                    issues, customItems, customNamespaces);
        }
    }

    private static Integer readInt(YamlDocument doc, String rel, String path, Object raw, int fallback,
                                   List<LintIssue> issues) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)
                    || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "必须是整数，实际为 " + ConfigLint.describe(raw)));
                return null;
            }
            return number.intValue();
        }
        if (raw instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "必须是整数，实际为 " + ConfigLint.describe(raw)));
                return null;
            }
        }
        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                "必须是整数，实际为 " + ConfigLint.describe(raw)));
        return null;
    }

    private static Long readLong(YamlDocument doc, String rel, String path, Object raw, long fallback,
                                 List<LintIssue> issues) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "必须是整数，实际为 " + ConfigLint.describe(raw)));
                return null;
            }
            return number.longValue();
        }
        if (raw instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "必须是整数，实际为 " + ConfigLint.describe(raw)));
                return null;
            }
        }
        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                "必须是整数，实际为 " + ConfigLint.describe(raw)));
        return null;
    }

    private static Double readDouble(YamlDocument doc, String rel, String path, Object raw, double fallback,
                                     List<LintIssue> issues) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.doubleValue();
        }
        if (raw instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                        "必须是数字，实际为 " + ConfigLint.describe(raw)));
                return null;
            }
        }
        issues.add(LintIssue.error("LINT_TYPE", rel, path, doc.lineOf(path),
                "必须是数字，实际为 " + ConfigLint.describe(raw)));
        return null;
    }

    private static boolean isCustomKey(String key) {
        return key != null && key.contains(":") && !"minecraft".equals(namespaceOf(key));
    }

    private static String namespaceOf(String key) {
        int colon = key.indexOf(':');
        return colon <= 0 ? "" : key.substring(0, colon).toLowerCase(Locale.ROOT);
    }
}
