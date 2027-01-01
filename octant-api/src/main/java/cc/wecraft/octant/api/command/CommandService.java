package cc.wecraft.octant.api.command;

import java.util.List;
import java.util.Optional;

/**
 * 统一命令注册管理器。
 *
 * <p>把 Bukkit Command 的注册、别名冲突、权限继承、子命令路由、Tab 补全、
 * 菜单分页和富文本渲染收在一个服务里。下游插件只描述命令树，不再各自
 * 继承 {@code Command} 或复制一套聊天菜单。</p>
 *
 * <p>约定：命令树不可变；同名注册会被拒绝而不是覆盖。需要热替换时先
 * {@link #unregister(String)} 再注册新规格。注册参数中的 owner 建议直接传
 * 插件名，管理器会在该插件 disable 时自动回收。</p>
 */
public interface CommandService {

    /** 不带 owner 注册；适合内核自身或测试。 */
    default CommandRegistration register(CommandSpec spec) {
        return register(spec, "anonymous");
    }

    /**
     * 注册根命令。名称或别名已被占用时抛 {@link CommandException}，不静默覆盖。
     *
     * @param owner 用于批量回收的归属标识，通常传插件名
     */
    CommandRegistration register(CommandSpec spec, String owner);

    /** 按根名或别名查找；未注册返回 empty。 */
    Optional<CommandRegistration> find(String nameOrAlias);

    /** 当前所有有效注册，顺序为注册顺序。 */
    List<CommandRegistration> registrations();

    /** 按根名或别名注销；未找到返回 false。 */
    boolean unregister(String nameOrAlias);

    /** 回收某个 owner 下的全部命令；用于插件卸载。 */
    void unregisterOwner(String owner);

    /** 注销全部命令；内核关闭时调用。 */
    void unregisterAll();

    /**
     * 打开某个根命令的菜单。
     *
     * <p>页面从 1 开始，越界会夹到有效范围；根命令不存在时向 source 发送
     * 错误并返回 false。</p>
     */
    boolean openMenu(CommandSource source, String rootNameOrAlias, int page);

    /** 默认打开第 1 页。 */
    default boolean openMenu(CommandSource source, String rootNameOrAlias) {
        return openMenu(source, rootNameOrAlias, 1);
    }
}
