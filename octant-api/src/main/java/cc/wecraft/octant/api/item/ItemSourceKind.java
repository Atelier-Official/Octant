package cc.wecraft.octant.api.item;

/**
 * 物品来源类型。
 *
 * <p>来源类型用于诊断、日志和探针输出；真正的解析仍由
 * {@link ItemSourceProvider#supports(String)} 决定。新增厂商时优先扩展本枚举，
 * 避免下游靠字符串猜来源。</p>
 */
public enum ItemSourceKind {

    /** 原版材质。 */
    VANILLA,

    /** MMOItems（类型 + 物品 ID）。 */
    MMOITEMS,

    /** NeigeItems。 */
    NEIGEITEMS,

    /** Nexo。 */
    NEXO,

    /** Oraxen。 */
    ORAXEN,

    /** ItemsAdder（命名空间 + 物品 ID）。 */
    ITEMSADDER,

    /** CraftEngine（命名空间 + 物品 ID）。 */
    CRAFTENGINE,

    /** RPGItems。 */
    RPGITEMS,

    /** SX-Item。 */
    SXITEM,

    /** 通用 PDC 标记物品；只识别，不负责创建。 */
    CUSTOM
}
