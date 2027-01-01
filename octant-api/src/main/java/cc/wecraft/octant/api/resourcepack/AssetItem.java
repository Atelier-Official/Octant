package cc.wecraft.octant.api.resourcepack;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 资源包资产清单中的一件物品资产。
 *
 * <p>v1 视觉规范固定命名约定：ID 为 {@code <namespace>:<item_id>}，其中
 * {@code item_id} 为小写 snake_case；物品定义、模型与贴图路径全部由 ID 推导，
 * 清单不提供任意路径覆盖，避免出现“清单写一套、包里放另一套”的漂移：</p>
 * <ul>
 *   <li>物品定义：{@code assets/<ns>/items/<id>.json}</li>
 *   <li>模型：{@code assets/<ns>/models/item/<id>.json}</li>
 *   <li>贴图：{@code assets/<ns>/textures/item/<id>.png}</li>
 * </ul>
 */
public record AssetItem(String id, String displayName, AssetRarity rarity) {

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern PATH = Pattern.compile("[a-z][a-z0-9_]{0,63}");
    private static final int MAX_DISPLAY_NAME = 64;

    public AssetItem {
        id = requireText(id, "asset id");
        displayName = requireText(displayName, "display name");
        if (displayName.length() > MAX_DISPLAY_NAME) {
            throw new IllegalArgumentException("display name is longer than "
                    + MAX_DISPLAY_NAME + " characters: " + displayName);
        }
        if (!isValidId(id)) {
            throw new IllegalArgumentException("invalid asset id: " + id
                    + " (expected <namespace>:<snake_case_item_id>)");
        }
        rarity = Objects.requireNonNull(rarity, "rarity");
    }

    /** ID 冒号前的命名空间。 */
    public String namespace() {
        return id.substring(0, id.indexOf(':'));
    }

    /** ID 冒号后的物品路径（snake_case）。 */
    public String path() {
        return id.substring(id.indexOf(':') + 1);
    }

    /** 物品定义 JSON 在资源包内的相对路径。 */
    public String itemDefinitionPath() {
        return "assets/" + namespace() + "/items/" + path() + ".json";
    }

    /** 模型 JSON 在资源包内的相对路径。 */
    public String modelPath() {
        return "assets/" + namespace() + "/models/item/" + path() + ".json";
    }

    /** 贴图 PNG 在资源包内的相对路径。 */
    public String texturePath() {
        return "assets/" + namespace() + "/textures/item/" + path() + ".png";
    }

    /** 模型资源位置，例如 {@code myplugin:item/chair}。 */
    public String modelId() {
        return namespace() + ":item/" + path();
    }

    /** 贴图资源位置（模型 {@code layer0} 的值），例如 {@code myplugin:item/chair}。 */
    public String textureId() {
        return namespace() + ":item/" + path();
    }

    /** 是否为 v1 规范允许的 {@code <namespace>:<snake_case_item_id>}。 */
    public static boolean isValidId(String id) {
        if (id == null) {
            return false;
        }
        int separator = id.indexOf(':');
        if (separator <= 0 || separator != id.lastIndexOf(':') || separator == id.length() - 1) {
            return false;
        }
        return NAMESPACE.matcher(id.substring(0, separator)).matches()
                && PATH.matcher(id.substring(separator + 1)).matches();
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
