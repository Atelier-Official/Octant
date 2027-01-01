package cc.wecraft.octant.api.datapack;

/**
 * 原版函数标签。Builder 只提供最常用的 load/tick；其他标签走通用 {@code tag} 或 raw。
 */
public enum FunctionTag {

    LOAD("load"),
    TICK("tick");

    private final String path;

    FunctionTag(String path) {
        this.path = path;
    }

    public String path() {
        return path;
    }
}
