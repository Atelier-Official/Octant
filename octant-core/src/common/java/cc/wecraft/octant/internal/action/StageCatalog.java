package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.StageDescriptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 阶段目录：内置 24 个阶段 + 下游注册的自定义阶段。
 *
 * <p>内置阶段名与 docs/12 的首批阶段一一对应，只登记元数据和必填参数；
 * 真正执行由 {@link ActionExecution} 负责。自定义阶段由
 * {@link SimpleStageRegistrationService} 写入。</p>
 *
 * <p>编译器与执行器共享同一个实例，所以注册后立刻对新编译的技能生效，
 * 不需要重建模块。</p>
 */
public final class StageCatalog {

    private final Map<String, StageDescriptor> builtin = new LinkedHashMap<>();
    private final Map<String, StageDescriptor> custom = new LinkedHashMap<>();

    public StageCatalog() {
        add("damage", "对目标造成伤害", Set.of("amount"));
        add("heal", "治疗目标", Set.of("amount"));
        add("potion", "施加药水效果", Set.of("effect", "duration"));
        add("knockback", "沿释放者朝向击退目标", Set.of("strength"));
        add("particle", "在目标位置生成粒子", Set.of());
        add("sound", "播放音效", Set.of("key"));
        add("message", "发送聊天消息", Set.of("text"));
        add("title", "发送标题", Set.of());
        add("actionbar", "发送 ActionBar", Set.of());
        add("command", "以释放者身份执行命令", Set.of("command"));
        add("give-item", "给予物品", Set.of("material"));
        add("take-item", "扣除物品", Set.of("material"));
        add("teleport", "传送实体", Set.of("mode"));
        add("spawn-entity", "生成实体", Set.of("type"));
        add("projectile", "发射抛射物", Set.of("type"));
        add("ray", "沿视线选择目标", Set.of("range"));
        add("area", "按半径选择目标", Set.of("radius"));
        add("delay", "延迟后续阶段", Set.of("duration"));
        add("repeat", "重复子管线", Set.of("times"));
        add("probability", "按概率执行子管线", Set.of("chance"));
        add("require", "条件门槛：表达式不成立时中止后续阶段（依赖 script 模块）", Set.of("condition"));
        add("condition", "条件分支：表达式成立执行 then 子管线，否则执行可选 else 子管线（依赖 script 模块）", Set.of("condition"));
        add("set-var", "变量赋值：将表达式结果写入当前执行作用域的局部变量（依赖 script 模块）", Set.of("name", "value"));
        add("timeline", "播放非循环时间线并按轨道值逐帧驱动粒子预设（依赖 animation 模块，阻塞至时间线结束）", Set.of("animation", "preset"));
    }

    private void add(String type, String description, Set<String> required) {
        builtin.put(type, new StageDescriptor(type, description, "main", required));
    }

    /** 内置阶段 + 自定义阶段的合并视图。 */
    Collection<StageDescriptor> descriptors() {
        List<StageDescriptor> all = new ArrayList<>(builtin.size() + custom.size());
        all.addAll(builtin.values());
        all.addAll(custom.values());
        return all;
    }

    boolean supports(String type) {
        return find(type) != null;
    }

    StageDescriptor find(String type) {
        if (type == null) {
            return null;
        }
        String key = type.trim().toLowerCase(Locale.ROOT);
        StageDescriptor descriptor = builtin.get(key);
        return descriptor != null ? descriptor : custom.get(key);
    }

    boolean custom(String type) {
        return type != null && custom.containsKey(type.trim().toLowerCase(Locale.ROOT));
    }

    Collection<StageDescriptor> customDescriptors() {
        return new ArrayList<>(custom.values());
    }

    /**
     * 登记自定义阶段；类型与内置或已有自定义阶段重复时返回 {@code false}。
     */
    boolean addCustom(StageDescriptor descriptor) {
        if (descriptor == null || descriptor.type().isBlank()) {
            return false;
        }
        String type = descriptor.type();
        if (builtin.containsKey(type) || custom.containsKey(type)) {
            return false;
        }
        custom.put(type, descriptor);
        return true;
    }

    /** 移除自定义阶段；原本不存在时返回 {@code false}。 */
    boolean removeCustom(String type) {
        return type != null && custom.remove(type.trim().toLowerCase(Locale.ROOT)) != null;
    }
}
