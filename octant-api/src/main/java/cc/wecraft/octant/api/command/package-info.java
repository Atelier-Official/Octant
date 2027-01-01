/**
 * 统一命令契约。
 *
 * <p>设计目标：下游插件只描述“命令树 + 处理器 + 补全器”，不继承 Bukkit
 * Command，也不自己写分页与颜色布局。API 不依赖 Paper，核心负责把
 * {@link cc.wecraft.octant.api.command.CommandSource} 和
 * {@link cc.wecraft.octant.api.command.CommandText} 适配到具体服务端。</p>
 *
 * <p>最小示例：</p>
 *
 * <pre>{@code
 * CommandSpec spec = CommandSpec.builder("shop")
 *     .aliases("sh")
 *     .permission("shop.use")
 *     .description("商店")
 *     .subcommand(SubcommandSpec.builder("buy")
 *         .usage("<item> <amount>")
 *         .description("购买物品")
 *         .handler(ctx -> ctx.reply("已下单: " + ctx.arg(0)))
 *         .completer((ctx, input) -> List.of("apple", "bread"))
 *         .build())
 *     .build();
 * octant.commands().register(spec, plugin.getName());
 * }</pre>
 *
 * <p>菜单、分页、权限继承与 Tab 补全由管理器统一处理；无参数执行且没有根
 * 处理器时默认打开菜单。{@code /shop help 2} 可翻到第 2 页。</p>
 */
package cc.wecraft.octant.api.command;
