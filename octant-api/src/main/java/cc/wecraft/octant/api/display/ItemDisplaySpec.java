package cc.wecraft.octant.api.display;

import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.inventory.ItemStack;

import java.util.Objects;

/**
 * 一条物品展示实体的创建参数。
 *
 * @param location      世界坐标；世界不能为空
 * @param item          展示的物品，构造时复制一份
 * @param billboard     朝向
 * @param viewRange     可见范围比例，0–1，1 为默认
 * @param durationTicks 存活 tick，0 表示不自动回收
 */
public record ItemDisplaySpec(Location location, ItemStack item, Display.Billboard billboard,
                              float viewRange, int durationTicks) {

    public ItemDisplaySpec {
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(item, "item");
        item = item.clone();
        billboard = billboard == null ? Display.Billboard.FIXED : billboard;
        if (viewRange <= 0.0f || viewRange > 1.0f) {
            throw new IllegalArgumentException("viewRange must be in (0, 1]");
        }
        if (durationTicks < 0) {
            throw new IllegalArgumentException("durationTicks must not be negative");
        }
    }

    /** 固定朝向、不自动回收。 */
    public static ItemDisplaySpec of(Location location, ItemStack item) {
        return new ItemDisplaySpec(location, item, Display.Billboard.FIXED, 1.0f, 0);
    }

    public ItemDisplaySpec withDurationTicks(int ticks) {
        return new ItemDisplaySpec(location, item, billboard, viewRange, ticks);
    }
}
