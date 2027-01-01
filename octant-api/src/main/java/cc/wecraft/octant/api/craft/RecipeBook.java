package cc.wecraft.octant.api.craft;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 运行期配方册；同 ID 再注册表示替换配方定义。 */
public interface RecipeBook {

    void register(Recipe recipe);

    Optional<Recipe> find(String recipeId);

    List<Recipe> all();

    /** 按当前 UnlockService 过滤玩家可见配方。 */
    List<Recipe> visible(UUID playerId);

    /**
     * 某个工位上的全部配方，供工位菜单、诊断与内容校验使用。
     *
     * <p>空或空白工位返回空列表；结果不排序，取注册顺序。</p>
     */
    default List<Recipe> byStation(String station) {
        if (station == null || station.isBlank()) {
            return List.of();
        }
        String key = station.trim();
        return all().stream()
                .filter(recipe -> recipe.station().equals(key))
                .toList();
    }

    /** 某个工位上玩家当前可见的配方，语义同 {@link #visible(UUID)} 叠加工位过滤。 */
    default List<Recipe> visibleByStation(UUID playerId, String station) {
        if (station == null || station.isBlank()) {
            return List.of();
        }
        String key = station.trim();
        return visible(playerId).stream()
                .filter(recipe -> recipe.station().equals(key))
                .toList();
    }

    /** 移除指定配方；默认实现不支持移除时返回 {@code false}。 */
    default boolean unregister(String recipeId) {
        return false;
    }
}
