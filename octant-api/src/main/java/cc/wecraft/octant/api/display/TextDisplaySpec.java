package cc.wecraft.octant.api.display;

import cc.wecraft.octant.api.text.TextContext;
import org.bukkit.Location;
import org.bukkit.entity.Display;

import java.util.Objects;

/**
 * 一条文本展示实体的创建参数。
 *
 * @param location        世界坐标；世界不能为空
 * @param text            待渲染文本，按 {@code context} 解析；不做玩家输入信任
 * @param context         文本上下文，默认 {@link TextContext#UNTRUSTED}
 * @param billboard       朝向
 * @param seeThrough      是否可透过方块看到
 * @param shadow          是否显示文字阴影
 * @param viewRange       可见范围比例，0–1，1 为默认
 * @param lineWidth       自动换行宽度（像素）
 * @param backgroundAlpha 背景不透明度，0–255，0 为透明
 * @param durationTicks   存活 tick，0 表示不自动回收
 */
public record TextDisplaySpec(Location location, String text, TextContext context,
                              Display.Billboard billboard, boolean seeThrough, boolean shadow,
                              float viewRange, int lineWidth, int backgroundAlpha,
                              int durationTicks) {

    public TextDisplaySpec {
        Objects.requireNonNull(location, "location");
        text = Objects.requireNonNull(text, "text");
        context = context == null ? TextContext.UNTRUSTED : context;
        billboard = billboard == null ? Display.Billboard.CENTER : billboard;
        if (viewRange <= 0.0f || viewRange > 1.0f) {
            throw new IllegalArgumentException("viewRange must be in (0, 1]");
        }
        if (lineWidth < 1) {
            throw new IllegalArgumentException("lineWidth must be positive");
        }
        if (backgroundAlpha < 0 || backgroundAlpha > 255) {
            throw new IllegalArgumentException("backgroundAlpha must be in [0, 255]");
        }
        if (durationTicks < 0) {
            throw new IllegalArgumentException("durationTicks must not be negative");
        }
    }

    /** 默认样式、不自动回收。 */
    public static TextDisplaySpec of(Location location, String text) {
        return new TextDisplaySpec(location, text, TextContext.UNTRUSTED,
                Display.Billboard.CENTER, false, false, 1.0f, 200, 0, 0);
    }

    public TextDisplaySpec withDurationTicks(int ticks) {
        return new TextDisplaySpec(location, text, context, billboard, seeThrough, shadow,
                viewRange, lineWidth, backgroundAlpha, ticks);
    }

    public TextDisplaySpec withBillboard(Display.Billboard value) {
        return new TextDisplaySpec(location, text, context, value, seeThrough, shadow,
                viewRange, lineWidth, backgroundAlpha, durationTicks);
    }

    public TextDisplaySpec withSeeThrough(boolean value) {
        return new TextDisplaySpec(location, text, context, billboard, value, shadow,
                viewRange, lineWidth, backgroundAlpha, durationTicks);
    }
}
