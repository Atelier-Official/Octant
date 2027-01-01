package cc.wecraft.octant.api.command;

import java.util.UUID;

/**
 * 命令执行者的内核视图。
 *
 * <p>这是 API 与 Bukkit 的隔离层：API 不出现 {@code CommandSender}，核心把
 * Bukkit 的玩家/控制台包装成这个接口。下游真要拿原生对象（例如给玩家发
 * 物品），用 {@link #nativeSource()} 做一次显式转换；这样“跨版本 API 不泄漏
 * Paper 类型”的约定不会被悄悄破坏。</p>
 */
public interface CommandSource {

    /** 显示名：玩家名或控制台名。 */
    String name();

    /** 是否玩家。控制台、命令方块、RCON 都返回 false。 */
    boolean isPlayer();

    /** 玩家 UUID；非玩家返回 null。 */
    UUID uniqueId();

    /**
     * 权限判断。权限串为空或 null 时视为“不需要权限”，返回 true。
     *
     * <p>这样命令节点可以只在需要限制的地方写权限，不用给每个子命令重复
     * 父节点的权限串。</p>
     */
    boolean hasPermission(String permission);

    /** 是否 OP；用于没有权限插件时的兜底。 */
    boolean isOp();

    /** 发送一条已经由调用方决定解析方式的文本。 */
    void send(CommandText text);

    /**
     * 原生执行者对象；1.21/26 线当前都是 {@code org.bukkit.command.CommandSender}。
     *
     * <p>只建议在命令处理器内部做一次类型判断后使用，不要把该对象缓存到
     * 跨 tick 的服务里。</p>
     */
    Object nativeSource();
}
