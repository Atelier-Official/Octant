package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.craft.Recipe;
import cc.wecraft.octant.api.craft.RecipeBook;
import cc.wecraft.octant.api.craft.UnlockService;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 保留注册顺序的配方册，读取时使用当前 UnlockService。
 *
 * <p>每条配方记录来源，配置重载只清理 {@code config:} 前缀的条目，业务通过
 * {@link #register(Recipe)} 直接注册的配方不会被顺带删除。</p>
 */
public final class SimpleRecipeBook implements RecipeBook {

    /** 业务 API 注册：重载时保留。 */
    public static final String SOURCE_API = "api";
    /** 配置文件来源前缀，后接文件名。 */
    public static final String SOURCE_CONFIG = "config:";

    private final Supplier<UnlockService> unlocks;
    private final Map<String, Recipe> recipes = new LinkedHashMap<>();
    private final Map<String, String> sources = new LinkedHashMap<>();

    public SimpleRecipeBook(Supplier<UnlockService> unlocks) {
        this.unlocks = Objects.requireNonNull(unlocks, "unlocks");
    }

    @Override
    public synchronized void register(Recipe recipe) {
        registerSourced(recipe, SOURCE_API);
    }

    /** 按来源注册；同 ID 覆盖旧定义并更新来源。 */
    public synchronized void registerSourced(Recipe recipe, String source) {
        String id = Objects.requireNonNull(recipe, "recipe").id();
        recipes.put(id, recipe);
        sources.put(id, Objects.requireNonNull(source, "source"));
    }

    /** 移除来源以给定前缀开头的配方，返回移除数量。 */
    public synchronized int removeSourcePrefix(String prefix) {
        int removed = 0;
        Iterator<Map.Entry<String, String>> iterator = sources.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, String> entry = iterator.next();
            if (entry.getValue().startsWith(prefix)) {
                recipes.remove(entry.getKey());
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }

    /** 诊断用：配方 ID 对应的来源。 */
    public synchronized Optional<String> source(String recipeId) {
        return Optional.ofNullable(sources.get(recipeId));
    }

    @Override
    public synchronized boolean unregister(String recipeId) {
        if (recipes.remove(recipeId) == null) {
            return false;
        }
        sources.remove(recipeId);
        return true;
    }

    @Override
    public synchronized Optional<Recipe> find(String recipeId) {
        return Optional.ofNullable(recipes.get(recipeId));
    }

    @Override
    public synchronized List<Recipe> all() {
        return List.copyOf(recipes.values());
    }

    @Override
    public List<Recipe> visible(UUID playerId) {
        List<Recipe> snapshot = all();
        UnlockService unlockService = unlocks.get();
        List<Recipe> visible = new ArrayList<>();
        for (Recipe recipe : snapshot) {
            if (unlockService.unlocked(playerId, recipe)) {
                visible.add(recipe);
            }
        }
        return List.copyOf(visible);
    }
}
