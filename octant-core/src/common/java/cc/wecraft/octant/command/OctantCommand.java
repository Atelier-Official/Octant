package cc.wecraft.octant.command;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigException;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.ModuleState;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionService;
import cc.wecraft.octant.api.action.StageDescriptor;
import cc.wecraft.octant.api.command.CommandContext;
import cc.wecraft.octant.api.command.CommandException;
import cc.wecraft.octant.api.command.CommandRegistration;
import cc.wecraft.octant.api.command.CommandSpec;
import cc.wecraft.octant.api.command.CommandTheme;
import cc.wecraft.octant.api.command.SubcommandSpec;
import cc.wecraft.octant.api.craft.CraftService;
import cc.wecraft.octant.api.craft.RecipeLoadReport;
import cc.wecraft.octant.api.tx.TxStatus;
import cc.wecraft.octant.api.tx.TxStatusService;
import cc.wecraft.octant.internal.action.ItemKeyMatcher;
import cc.wecraft.octant.internal.diag.OctantDiagnostics;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 内置 /octant 命令的规格定义。
 *
 * <p>这个类不再继承 Bukkit {@code Command}，而是把命令树交给
 * {@code CommandService} 统一注册。这样 /octant 与下游命令走完全相同的路由、
 * 补全、菜单和权限逻辑，诊断命令本身就是命令管理器的一个真实消费者。</p>
 */
public final class OctantCommand {

    private OctantCommand() {
    }

    public static CommandSpec spec(OctantApi api, OctantDiagnostics diagnostics) {
        return CommandSpec.builder("octant")
                .aliases("ztcd")
                .permission("octant.admin")
                .description("Octant 内核诊断、配置重载与运维")
                .usage("<status|doctor|preflight|dump|flush|modules|libs|reload [action|craft|all]|action <list|stages|cast|reload>|tx status|commands>")
                // 诊断命令条目少，3 条/页能直接验证翻页；下游默认仍是 8 条/页。
                .theme(CommandTheme.defaults(3))
                .subcommand(SubcommandSpec.builder("status")
                        .description("查看版本线、模块数与能力位")
                        .handler(context -> status(api, context))
                        .build())
                .subcommand(SubcommandSpec.builder("doctor")
                        .description("运行环境自检：平台/Java/配置/模块/能力位/库/数据/tx/目录")
                        .handler(context -> doctor(diagnostics, context))
                        .build())
                .subcommand(SubcommandSpec.builder("preflight")
                        .description("只读持久化预检：数据目录/磁盘余量/WAL 残留/最近备份新鲜度（只告警不改数据）")
                        .handler(context -> preflight(diagnostics, context))
                        .build())
                .subcommand(SubcommandSpec.builder("dump")
                        .description("生成脱敏诊断包到 plugins/Octant/dumps/（保留最近 10 份）")
                        .handler(context -> dump(diagnostics, context))
                        .build())
                .subcommand(SubcommandSpec.builder("flush")
                        .description("同步刷新 data 写队列与 tx 事务日志（阻塞到落盘完成）")
                        .handler(context -> flush(diagnostics, context))
                        .build())
                .subcommand(SubcommandSpec.builder("modules")
                        .description("列出模块及其生命周期状态")
                        .handler(context -> modules(api, context))
                        .build())
                .subcommand(SubcommandSpec.builder("libs")
                        .description("查看库加载报告、来源与降级状态")
                        .usage("[页码]")
                        .completer((context, input) -> reportPageSuggestions(api,
                                context.theme().pageSize()))
                        .handler(context -> libs(api, context))
                        .build())
                .subcommand(SubcommandSpec.builder("reload")
                        .description("刷新配置快照；reload action/craft 重载技能/配方目录；reload all 为安全复合")
                        .usage("[action|craft|all]")
                        .completer((context, input) -> List.of("action", "craft", "all"))
                        .handler(context -> reload(api, context))
                        .build())
                .subcommand(SubcommandSpec.builder("action")
                        .description("技能表、阶段表、手动释放与重载")
                        .usage("<list|stages|cast|reload>")
                        .child(SubcommandSpec.builder("list")
                                .description("列出已编译技能")
                                .usage("[页码]")
                                .completer((context, input) -> pageSuggestions(
                                        actionService(api).all().size(), context.theme().pageSize()))
                                .handler(context -> actionList(api, context))
                                .build())
                        .child(SubcommandSpec.builder("stages")
                                .description("列出内置阶段与必填参数")
                                .usage("[页码]")
                                .completer((context, input) -> pageSuggestions(
                                        actionService(api).stages().descriptors().size(),
                                        context.theme().pageSize()))
                                .handler(context -> actionStages(api, context))
                                .build())
                        .child(SubcommandSpec.builder("cast")
                                .description("以命令触发方式手动释放技能")
                                .usage("<技能id> [玩家名]")
                                .completer((context, input) -> castSuggestions(api, context, input))
                                .handler(context -> actionCast(api, context))
                                .build())
                        .child(SubcommandSpec.builder("match")
                                .description("检查主手物品是否匹配触发器物品键")
                                .usage("<物品键> [pdc键] [pdc值]")
                                .handler(context -> actionMatch(context))
                                .build())
                        .child(SubcommandSpec.builder("reload")
                                .description("只重载 action/skills")
                                .handler(context -> actionReload(api, context))
                                .build())
                        .build())
                .subcommand(SubcommandSpec.builder("tx")
                        .description("事务指标：begin/settle/commit/rollback/fail 计数与在库数量")
                        .usage("status")
                        .child(SubcommandSpec.builder("status")
                                .description("查看 tx 运行时指标")
                                .handler(context -> txStatus(api, context))
                                .build())
                        .build())
                .subcommand(SubcommandSpec.builder("commands")
                        .description("列出已注册根命令、owner 与子命令数")
                        .usage("[页码]")
                        .completer((context, input) -> pageSuggestions(
                                context.service().registrations().size(), context.theme().pageSize()))
                        .handler(context -> commands(context))
                        .build())
                .build();
    }

    private static void status(OctantApi api, CommandContext context) {
        CommandTheme theme = context.theme();
        String line = api.platform().line();
        StringBuilder out = new StringBuilder();
        out.append(color(theme.primary())).append("Octant")
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("api=").append(api.apiVersion())
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("line=").append(line)
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("server=").append(api.platform().serverVersion())
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("java=").append(api.platform().javaVersion())
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("compat=").append(api.platform().compatible())
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("modules=")
                .append(api.modules().order().stream()
                        .filter(id -> api.modules().state(id) == ModuleState.ENABLED)
                        .count())
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("commands=")
                .append(api.commands().registrations().size());

        StringBuilder capabilities = new StringBuilder();
        for (Capability capability : Capability.values()) {
            if (!api.capabilities().has(capability)) {
                continue;
            }
            if (capabilities.length() > 0) {
                capabilities.append(color(theme.muted())).append(", ");
            }
            capabilities.append(color(theme.success())).append(capability.name());
        }
        out.append('\n').append(color(theme.muted())).append("capabilities  ")
                .append(capabilities);
        context.replyMini(out.toString());
    }

    /**
     * 环境自检：输出稳定的 {@code verdict=PASS|WARN|FAIL} 与逐项 {@code [PASS]/[WARN]/[FAIL]}，
     * 非 PASS 项附带一行修复建议。所有动态文本都按 MiniMessage 转义，避免错误信息里的
     * 尖括号被当成标签吞掉。
     */
    private static void doctor(OctantDiagnostics diagnostics, CommandContext context) {
        OctantDiagnostics.DoctorReport report = diagnostics.doctor();
        CommandTheme theme = context.theme();
        String verdict = report.verdict();
        String verdictColor = switch (verdict) {
            case "FAIL" -> theme.error();
            case "WARN" -> "gold";
            default -> theme.success();
        };
        StringBuilder out = new StringBuilder(512);
        out.append(color(theme.primary())).append("Octant doctor")
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("PASS=").append(report.passes())
                .append(color(theme.muted())).append(" WARN=").append(report.warns())
                .append(color(theme.muted())).append(" FAIL=").append(report.fails())
                .append(color(theme.muted())).append("  |  verdict=")
                .append(color(verdictColor)).append(verdict);
        for (OctantDiagnostics.Check check : report.checks()) {
            String levelColor = switch (check.level()) {
                case FAIL -> theme.error();
                case WARN -> "gold";
                default -> theme.success();
            };
            String mark = switch (check.level()) {
                case FAIL -> "✖";
                case WARN -> "⚠";
                default -> "✔";
            };
            out.append('\n').append(color(levelColor)).append(mark)
                    .append(" [").append(check.level()).append("] ")
                    .append(color(theme.secondary())).append(check.id())
                    .append(color(theme.muted())).append("  ").append(safeMini(check.detail()));
            if (check.level() != OctantDiagnostics.Level.PASS && !check.fix().isBlank()) {
                out.append('\n').append(color(theme.muted())).append("      fix: ")
                        .append(safeMini(check.fix()));
            }
        }
        context.replyMini(out.toString());
    }

    /**
     * 只读持久化预检：输出稳定的 {@code verdict=PASS|WARN|FAIL} 与固定 4 项
     * {@code [PASS]/[WARN]/[FAIL]}（folder/disk/wal/backup）；不创建、不清理、不修改任何数据。
     */
    private static void preflight(OctantDiagnostics diagnostics, CommandContext context) {
        OctantDiagnostics.PreflightReport report = diagnostics.preflight();
        CommandTheme theme = context.theme();
        String verdict = report.verdict();
        String verdictColor = switch (verdict) {
            case "FAIL" -> theme.error();
            case "WARN" -> "gold";
            default -> theme.success();
        };
        StringBuilder out = new StringBuilder(384);
        out.append(color(theme.primary())).append("Octant preflight")
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("PASS=").append(report.passes())
                .append(color(theme.muted())).append(" WARN=").append(report.warns())
                .append(color(theme.muted())).append(" FAIL=").append(report.fails())
                .append(color(theme.muted())).append("  |  verdict=")
                .append(color(verdictColor)).append(verdict);
        for (OctantDiagnostics.Check check : report.checks()) {
            String levelColor = switch (check.level()) {
                case FAIL -> theme.error();
                case WARN -> "gold";
                default -> theme.success();
            };
            String mark = switch (check.level()) {
                case FAIL -> "✖";
                case WARN -> "⚠";
                default -> "✔";
            };
            out.append('\n').append(color(levelColor)).append(mark)
                    .append(" [").append(check.level()).append("] ")
                    .append(color(theme.secondary())).append(check.id())
                    .append(color(theme.muted())).append("  ").append(safeMini(check.detail()));
            if (check.level() != OctantDiagnostics.Level.PASS && !check.fix().isBlank()) {
                out.append('\n').append(color(theme.muted())).append("      fix: ")
                        .append(safeMini(check.fix()));
            }
        }
        context.replyMini(out.toString());
    }

    private static void dump(OctantDiagnostics diagnostics, CommandContext context) {
        OctantDiagnostics.DumpResult result;
        try {
            result = diagnostics.dump();
        } catch (IOException | RuntimeException error) {
            String message = error.getMessage() == null
                    ? error.getClass().getSimpleName() : error.getMessage();
            throw new CommandException("诊断包写入失败: " + message);
        }
        context.reply("dump: " + result.relativeName()
                + "  lines=" + result.lines()
                + "  bytes=" + result.bytes());
    }

    private static void flush(OctantDiagnostics diagnostics, CommandContext context) {
        OctantDiagnostics.FlushResult result = diagnostics.flush();
        String line = "flush: data=" + (result.dataAttempted() ? result.dataDetail() : "skipped")
                + "  tx-journal=" + (result.txAttempted() ? result.txDetail() : "skipped")
                + "  took=" + result.millis() + "ms";
        if (!result.problems().isEmpty()) {
            throw new CommandException("flush 未完成: " + String.join("; ", result.problems())
                    + "  [" + line + "]");
        }
        context.reply(line);
    }

    private static void txStatus(OctantApi api, CommandContext context) {
        TxStatusService service = api.services().find(TxStatusService.class)
                .orElseThrow(() -> new CommandException("tx 模块未启用，无法读取事务指标。"));
        TxStatus status = service.status();
        CommandTheme theme = context.theme();
        StringBuilder out = new StringBuilder();
        out.append(color(theme.primary())).append("tx")
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("ledger=").append(status.ledgerPresent() ? "on" : "off")
                .append(color(theme.muted())).append("  |  ")
                .append(color(theme.secondary())).append("recovery=").append(status.recovery())
                .append('\n')
                .append(color(theme.secondary())).append("begin=").append(status.begins())
                .append(color(theme.muted())).append("  settle=").append(status.settles())
                .append(color(theme.muted())).append("  commit=").append(status.commits())
                .append(color(theme.muted())).append("  rollback=").append(status.rollbacks())
                .append(color(theme.muted())).append("  fail=").append(status.failures())
                .append('\n')
                .append(color(theme.muted())).append("open=").append(status.openHandles())
                .append(color(theme.muted())).append("  tickets=").append(status.tickets())
                .append(color(theme.muted())).append("  idempotency=").append(status.idempotencyClaims());
        context.replyMini(out.toString());
    }

    private static void modules(OctantApi api, CommandContext context) {
        CommandTheme theme = context.theme();
        StringBuilder out = new StringBuilder();
        out.append(color(theme.primary())).append("Octant modules").append('\n');
        for (ModuleId id : api.modules().order()) {
            ModuleState state = api.modules().state(id);
            String stateColor = switch (state) {
                case ENABLED -> theme.success();
                case FAILED -> theme.error();
                case LOADING -> theme.titleEnd();
                default -> theme.muted();
            };
            out.append(color(theme.border())).append("▸ ")
                    .append(color(theme.secondary())).append(id)
                    .append(color(theme.muted())).append("  ->  ")
                    .append(color(stateColor)).append(state)
                    .append('\n');
        }
        context.replyMini(out.toString());
    }

    /**
     * 展示 loader 阶段写下的库报告。
     *
     * <p>报告由 loader 在插件类加载前生成，不能通过模块服务查询；
     * 这里只读 plugins/Octant/libs/report.yml，避免把 loader 的内部模型
     * 暴露给 API。报告缺失说明 loader 没跑完或写盘失败，给出明确提示。</p>
     */
    private static void libs(OctantApi api, CommandContext context) {
        ConfigService service = api.services().find(ConfigService.class).orElse(null);
        if (service == null) {
            throw new CommandException("config 模块未就绪，无法读取库报告。");
        }
        ConfigFile report;
        try {
            report = service.load("libs/report");
        } catch (ConfigException error) {
            throw new CommandException("库加载报告不存在；请检查启动日志 "
                    + "libs/report.yml 与 libraries.yml。");
        }

        List<String> entries = report.getStringList("libraries");
        CommandTheme theme = context.theme();
        int pageSize = theme.pageSize();
        int pages = Math.max(1, (entries.size() + pageSize - 1) / pageSize);
        int page = pageNumber(context, pages);
        int from = (page - 1) * pageSize;
        int to = Math.min(from + pageSize, entries.size());

        StringBuilder out = new StringBuilder(256);
        out.append(color(theme.primary())).append("Octant libs")
                .append(color(theme.muted())).append("  mode=")
                .append(report.getString("mode", "unknown"))
                .append("  ").append(page).append('/').append(pages).append('\n');
        String summary = report.getString("summary", "");
        if (!summary.isBlank()) {
            out.append(color(theme.muted())).append(summary).append('\n');
        }
        for (int index = from; index < to; index++) {
            out.append(color(theme.border())).append("▸ ")
                    .append(color(theme.secondary())).append(entries.get(index))
                    .append('\n');
        }
        String fatal = report.getString("fatal", "");
        if (!fatal.isBlank()) {
            out.append(color(theme.error())).append("fatal  ").append(fatal).append('\n');
        }

        String previous = page > 1
                ? link(theme.success(), "/octant libs " + (page - 1), "‹ 上一页")
                : color(theme.muted()) + "‹ 上一页";
        String next = page < pages
                ? link(theme.success(), "/octant libs " + (page + 1), "下一页 ›")
                : color(theme.muted()) + "下一页 ›";
        out.append(color(theme.muted())).append("第 ").append(page).append('/').append(pages)
                .append(" 页    ").append(previous).append("    ").append(next);
        context.replyMini(out.toString());
    }

    private static List<String> reportPageSuggestions(OctantApi api, int pageSize) {
        ConfigService service = api.services().find(ConfigService.class).orElse(null);
        if (service == null) {
            return List.of();
        }
        try {
            ConfigFile report = service.load("libs/report");
            return pageSuggestions(report.getStringList("libraries").size(), pageSize);
        } catch (ConfigException error) {
            return List.of();
        }
    }

    /**
     * 热重载入口。边界见 docs/43-服主手册.md 的“热重载矩阵”：
     * <ul>
     *   <li>{@code reload}：只刷新配置快照，已启用模块不会重新读取配置值；</li>
     *   <li>{@code reload action} / {@code reload craft}：只重载各自内容目录；</li>
     *   <li>{@code reload all}：配置快照 + action 技能 + craft 配方，其余模块需重启；</li>
     *   <li>data/tx 落盘用 {@code /octant flush}，不是 reload。</li>
     * </ul>
     */
    private static void reload(OctantApi api, CommandContext context) {
        String module = context.arg(0);
        String normalized = module == null ? "" : module.trim().toLowerCase(Locale.ROOT);
        if (!normalized.isEmpty() && !"action".equals(normalized)
                && !"craft".equals(normalized) && !"all".equals(normalized)) {
            throw new CommandException("只支持 reload、reload action、reload craft 或 reload all；"
                    + "data/tx/economy 等模块的配置需重启生效，落盘请用 /octant flush。");
        }
        if ("action".equals(normalized)) {
            ActionService action = api.services().find(ActionService.class).orElse(null);
            if (action == null) {
                throw new CommandException("action 模块未启用，无法重载技能。");
            }
            action.reload();
            context.replyMini("<" + context.theme().success() + ">✔ </"
                    + context.theme().success() + "><gray>action 技能已重载。</gray>");
            return;
        }
        if ("craft".equals(normalized)) {
            craftReload(api, context);
            return;
        }
        if ("all".equals(normalized)) {
            reloadAll(api, context);
            return;
        }
        ConfigService service = api.services().find(ConfigService.class).orElse(null);
        if (service == null) {
            throw new CommandException("config 模块未就绪，无法重载。");
        }
        try {
            service.reload();
        } catch (ConfigException error) {
            throw new CommandException("配置重载失败: " + error.getMessage());
        }
        context.reply("reload: config=snapshot  （仅刷新配置快照；已启用模块的配置值需重启生效；"
                + "技能用 reload action，配方用 reload craft，两者与配置一起用 reload all）");
    }

    /**
     * 安全复合重载：配置快照 + action 技能 + craft 配方。
     *
     * <p>不触碰 data/tx/economy/item/datapack/resourcepack/stat/text/ui/work/display/kernel：
     * 这些模块在 onEnable 时解析配置并构建运行期对象，热替换会留下半新半旧状态，
     * 统一要求重启。任何一步失败都显式报错，不伪装成功。</p>
     */
    private static void reloadAll(OctantApi api, CommandContext context) {
        List<String> parts = new ArrayList<>();
        ConfigService configs = api.services().find(ConfigService.class).orElse(null);
        if (configs == null) {
            throw new CommandException("config 模块未就绪，无法重载。");
        }
        try {
            configs.reload();
        } catch (ConfigException error) {
            throw new CommandException("配置重载失败: " + error.getMessage());
        }
        parts.add("config=snapshot");
        ActionService action = api.services().find(ActionService.class).orElse(null);
        if (action == null) {
            parts.add("action=disabled");
        } else {
            action.reload();
            parts.add("action=" + action.all().size() + " skills");
        }
        CraftService craft = api.services().find(CraftService.class).orElse(null);
        if (craft == null) {
            parts.add("craft=disabled");
        } else {
            RecipeLoadReport report = craft.reloadRecipes();
            if (!report.clean()) {
                StringBuilder out = new StringBuilder(160);
                out.append("reload all 完成，但配方跳过 ").append(report.failed())
                        .append(" 条：").append(report.summary());
                for (String problem : report.problems()) {
                    out.append('\n').append("- ").append(problem);
                }
                out.append("\n已重载项: ").append(String.join("  ", parts));
                throw new CommandException(out.toString());
            }
            parts.add("craft=" + report.summary());
        }
        context.reply("reload all: " + String.join("  ", parts)
                + "  |  其余模块（data/tx/economy/item/datapack/resourcepack/stat/text/ui/work/display/kernel）配置需重启生效");
    }

    /**
     * 只重载配方目录，不碰其余模块配置。
     *
     * <p>业务 API 注册的配方会保留；失败条目按文件#配方键回报，避免服主只看到
     * 一个总数却不知道改哪一行。</p>
     */
    private static void craftReload(OctantApi api, CommandContext context) {
        CraftService craft = api.services().find(CraftService.class).orElse(null);
        if (craft == null) {
            throw new CommandException("craft 模块未启用，无法重载配方。");
        }
        RecipeLoadReport report = craft.reloadRecipes();
        if (!report.clean()) {
            StringBuilder out = new StringBuilder(160);
            out.append("配方重载完成，但跳过 ").append(report.failed()).append(" 条：")
                    .append(report.summary());
            for (String problem : report.problems()) {
                out.append('\n').append("- ").append(problem);
            }
            throw new CommandException(out.toString());
        }
        context.replyMini("<" + context.theme().success() + ">✔ </"
                + context.theme().success() + "><gray>配方已重载：" + report.summary() + "</gray>");
    }

    private static void actionReload(OctantApi api, CommandContext context) {
        ActionService action = actionService(api);
        action.reload();
        context.replyMini("<" + context.theme().success() + ">✔ </"
                + context.theme().success() + "><gray>action 技能已重载。</gray>");
    }

    private static void actionList(OctantApi api, CommandContext context) {
        ActionService action = actionService(api);
        List<ActionLine> lines = action.all();
        CommandTheme theme = context.theme();
        int pageSize = theme.pageSize();
        int pages = Math.max(1, (lines.size() + pageSize - 1) / pageSize);
        int page = pageNumber(context, pages);
        int from = (page - 1) * pageSize;
        int to = Math.min(from + pageSize, lines.size());

        StringBuilder out = new StringBuilder(256);
        out.append(color(theme.primary())).append("Octant actions")
                .append(color(theme.muted())).append("  ").append(page).append('/').append(pages)
                .append('\n');
        for (int index = from; index < to; index++) {
            ActionLine line = lines.get(index);
            out.append(color(theme.border())).append("▸ ")
                    .append(color(theme.secondary())).append(line.id())
                    .append(color(theme.muted())).append("  trigger=").append(line.triggerType())
                    .append("  stages=").append(line.stageCount())
                    .append("  cd=").append(line.cooldownTicks()).append("t")
                    .append("  energy=").append(line.energy())
                    .append('\n');
        }
        if (lines.isEmpty()) {
            out.append(color(theme.muted())).append("（技能表为空）").append('\n');
        }
        String previous = page > 1
                ? link(theme.success(), "/octant action list " + (page - 1), "‹ 上一页")
                : color(theme.muted()) + "‹ 上一页";
        String next = page < pages
                ? link(theme.success(), "/octant action list " + (page + 1), "下一页 ›")
                : color(theme.muted()) + "下一页 ›";
        out.append(color(theme.muted())).append("第 ").append(page).append('/').append(pages)
                .append(" 页    ").append(previous).append("    ").append(next);
        context.replyMini(out.toString());
    }

    private static void actionStages(OctantApi api, CommandContext context) {
        ActionService action = actionService(api);
        List<StageDescriptor> descriptors = action.stages().descriptors();
        CommandTheme theme = context.theme();
        int pageSize = theme.pageSize();
        int pages = Math.max(1, (descriptors.size() + pageSize - 1) / pageSize);
        int page = pageNumber(context, pages);
        int from = (page - 1) * pageSize;
        int to = Math.min(from + pageSize, descriptors.size());

        StringBuilder out = new StringBuilder(256);
        out.append(color(theme.primary())).append("Octant action stages")
                .append(color(theme.muted())).append("  ").append(page).append('/').append(pages)
                .append('\n');
        for (int index = from; index < to; index++) {
            StageDescriptor descriptor = descriptors.get(index);
            out.append(color(theme.border())).append("▸ ")
                    .append(color(theme.secondary())).append(descriptor.type())
                    .append(color(theme.muted())).append("  thread=").append(descriptor.threadModel())
                    .append("  req=").append(descriptor.requiredParameters().isEmpty()
                            ? "-" : String.join(",", descriptor.requiredParameters()))
                    .append(color(theme.muted())).append("  ").append(descriptor.description())
                    .append('\n');
        }
        String previous = page > 1
                ? link(theme.success(), "/octant action stages " + (page - 1), "‹ 上一页")
                : color(theme.muted()) + "‹ 上一页";
        String next = page < pages
                ? link(theme.success(), "/octant action stages " + (page + 1), "下一页 ›")
                : color(theme.muted()) + "下一页 ›";
        out.append(color(theme.muted())).append("第 ").append(page).append('/').append(pages)
                .append(" 页    ").append(previous).append("    ").append(next);
        context.replyMini(out.toString());
    }

    private static void actionCast(OctantApi api, CommandContext context) {
        ActionService action = actionService(api);
        String skillId = context.arg(0);
        if (skillId == null || skillId.isBlank()) {
            throw new CommandException("用法：/octant action cast <技能id> [玩家名]");
        }
        ActionLine line = action.find(skillId).orElse(null);
        if (line == null) {
            throw new CommandException("技能不存在: " + skillId + "（用 /octant action list 查看）");
        }
        Player player = resolveCaster(context);
        if (player == null) {
            throw new CommandException("控制台执行需要玩家名：/octant action cast <技能id> <玩家名>");
        }
        ActionContext actionContext = new ActionContext(
                player.getUniqueId(),
                null,
                player.getWorld().getName(),
                "command",
                Map.of(),
                Map.of());
        ActionResult result = action.runner().run(actionContext, line);
        StringBuilder out = new StringBuilder(128);
        out.append(result.success() ? "✔ " : "✘ ")
                .append("释放 ").append(line.id())
                .append("  玩家=").append(player.getName())
                .append("  hits=").append(result.hits())
                .append("  scheduled=").append(result.scheduled());
        if (!result.success()) {
            out.append("  failure=").append(result.failure());
            if (!result.message().isBlank()) {
                out.append("  ").append(result.message());
            }
        }
        int traceSize = result.trace().size();
        for (int index = Math.max(0, traceSize - 6); index < traceSize; index++) {
            out.append('\n').append("  · ").append(result.trace().get(index));
        }
        context.reply(out.toString());
    }

    private static void actionMatch(CommandContext context) {
        String configured = context.arg(0);
        if (configured == null || configured.isBlank()) {
            throw new CommandException("用法：/octant action match <物品键> [pdc键] [pdc值]");
        }
        ItemStack item;
        if (context.arg(1) == null) {
            Player player = context.source().nativeSource() instanceof Player source ? source : null;
            if (player == null) {
                throw new CommandException("控制台需要 pdc 键值：/octant action match <物品键> <pdc键> [pdc值]");
            }
            item = player.getInventory().getItemInMainHand();
        } else {
            NamespacedKey pdcKey = NamespacedKey.fromString(context.arg(1));
            if (pdcKey == null) {
                throw new CommandException("PDC 键必须带命名空间，例如 veyra:item");
            }
            item = new ItemStack(Material.BLAZE_ROD);
            ItemMeta meta = item.getItemMeta();
            String value = context.arg(2);
            if (value == null || value.isBlank()) {
                meta.getPersistentDataContainer().set(pdcKey, PersistentDataType.BYTE, (byte) 1);
            } else {
                meta.getPersistentDataContainer().set(pdcKey, PersistentDataType.STRING, value);
            }
            item.setItemMeta(meta);
        }
        if (item == null || item.getType() == Material.AIR) {
            throw new CommandException("主手没有物品");
        }
        boolean matched = ItemKeyMatcher.matches(item, configured);
        context.reply("match=" + matched
                + "  material=" + item.getType().getKey()
                + "  configured=" + configured);
    }

    private static Player resolveCaster(CommandContext context) {
        String name = context.arg(1);
        if (name != null && !name.isBlank()) {
            Player player = Bukkit.getPlayerExact(name);
            if (player == null) {
                throw new CommandException("玩家不在线: " + name);
            }
            return player;
        }
        return context.source().nativeSource() instanceof Player player ? player : null;
    }

    private static List<String> castSuggestions(OctantApi api, CommandContext context, String input) {
        ActionService action = api.services().find(ActionService.class).orElse(null);
        if (action == null) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        if (context.args().size() <= 1) {
            for (ActionLine line : action.all()) {
                values.add(line.id());
            }
        } else {
            for (Player player : Bukkit.getOnlinePlayers()) {
                values.add(player.getName());
            }
        }
        String prefix = input == null ? "" : input.toLowerCase(java.util.Locale.ROOT);
        values.removeIf(value -> !value.toLowerCase(java.util.Locale.ROOT).startsWith(prefix));
        return values;
    }

    private static ActionService actionService(OctantApi api) {
        ActionService action = api.services().find(ActionService.class).orElse(null);
        if (action == null) {
            throw new CommandException("action 模块未启用。");
        }
        return action;
    }

    private static void commands(CommandContext context) {
        List<CommandRegistration> registrations = context.service().registrations();
        CommandTheme theme = context.theme();
        int pageSize = theme.pageSize();
        int pages = Math.max(1, (registrations.size() + pageSize - 1) / pageSize);
        int page = pageNumber(context, pages);
        int from = (page - 1) * pageSize;
        int to = Math.min(from + pageSize, registrations.size());

        StringBuilder out = new StringBuilder(256);
        out.append(color(theme.primary())).append("Octant commands")
                .append(color(theme.muted())).append("  ").append(page).append('/').append(pages)
                .append('\n');
        for (int i = from; i < to; i++) {
            CommandRegistration registration = registrations.get(i);
            CommandSpec spec = registration.spec();
            out.append(color(theme.border())).append("▸ ")
                    .append(color(theme.secondary())).append('/').append(spec.name())
                    .append(color(theme.muted())).append("  owner=").append(registration.owner())
                    .append("  sub=").append(spec.subcommands().size());
            if (!spec.aliases().isEmpty()) {
                out.append(color(theme.muted())).append("  alias=")
                        .append(String.join(",", spec.aliases()));
            }
            if (spec.permission() != null) {
                out.append(color(theme.muted())).append("  perm=").append(spec.permission());
            }
            out.append('\n');
        }

        String previous = page > 1
                ? link(theme.success(), "/octant commands " + (page - 1), "‹ 上一页")
                : color(theme.muted()) + "‹ 上一页";
        String next = page < pages
                ? link(theme.success(), "/octant commands " + (page + 1), "下一页 ›")
                : color(theme.muted()) + "下一页 ›";
        out.append(color(theme.muted())).append("第 ").append(page).append('/').append(pages)
                .append(" 页    ").append(previous).append("    ").append(next);
        context.replyMini(out.toString());
    }

    private static int pageNumber(CommandContext context, int pages) {
        String raw = context.arg(0);
        if (raw == null) {
            return 1;
        }
        int page;
        try {
            page = Integer.parseInt(raw);
        } catch (NumberFormatException error) {
            throw new CommandException("页码必须是数字。");
        }
        return Math.max(1, Math.min(page, pages));
    }

    private static List<String> pageSuggestions(int itemCount, int pageSize) {
        int pages = Math.max(1, (itemCount + pageSize - 1) / pageSize);
        java.util.ArrayList<String> values = new java.util.ArrayList<>(pages);
        for (int page = 1; page <= pages; page++) {
            values.add(Integer.toString(page));
        }
        return List.copyOf(values);
    }

    /** 把动态文本转成 MiniMessage 安全文本（转义反斜杠与左尖括号，避免被当标签解析）。 */
    private static String safeMini(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("<", "\\<");
    }

    private static String link(String color, String command, String text) {
        return "<click:run_command:'" + command + "'>"
                + color(color) + text + "</click>";
    }

    private static String color(String value) {
        return "<" + value + ">";
    }
}
