package cc.wecraft.octant.api.craft;

import org.bukkit.Material;
import org.bukkit.block.Block;

import java.util.Optional;
import java.util.Set;

/**
 * 工位方块注册表：把方块类型映射到配方里的 `station` 键。
 *
 * <p>craft 只用它把 Bukkit 的右键/破坏事件翻译成 {@link CraftStationInteractEvent}
 * 与 {@link CraftStationBreakEvent}，不负责打开菜单、读条界面或工位持久化。
 * 业务可以在运行期注册，也可以由 `modules/craft.yml` 的 `stations.bindings`
 * 在启动时批量注册。</p>
 *
 * <p>同一方块类型只保留一个工位；后注册会覆盖先注册并给出警告。所有方法都在
 * 主线程调用。</p>
 */
public interface CraftStationService {

    /** 注册一个工位方块；同一 station 可注册多个方块。 */
    void register(String station, Material material);

    /** 移除该 station 的全部方块映射；不存在时为空操作。 */
    void unregister(String station);

    /** 当前已注册的工位 ID 快照。 */
    Set<String> stations();

    /** 方块对应的工位 ID；未注册时为空。 */
    Optional<String> stationAt(Block block);
}
