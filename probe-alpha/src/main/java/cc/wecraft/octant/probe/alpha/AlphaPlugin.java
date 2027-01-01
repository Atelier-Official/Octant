package cc.wecraft.octant.probe.alpha;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.ProbeCounter;
import cc.wecraft.octant.api.ServiceRegistry;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionException;
import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionService;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.CustomTriggerService;
import cc.wecraft.octant.api.action.StageDescriptor;
import cc.wecraft.octant.api.action.StageRegistrationService;
import cc.wecraft.octant.api.action.StageRegistry;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationHandle;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationSample;
import cc.wecraft.octant.api.animation.AnimationService;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ParticleShape;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;
import cc.wecraft.octant.api.attribute.AttributeException;
import cc.wecraft.octant.api.attribute.AttributeHandle;
import cc.wecraft.octant.api.attribute.AttributeService;
import cc.wecraft.octant.api.command.CommandContext;
import cc.wecraft.octant.api.command.CommandRegistration;
import cc.wecraft.octant.api.command.CommandSpec;
import cc.wecraft.octant.api.command.SubcommandSpec;
import cc.wecraft.octant.api.craft.CraftException;
import cc.wecraft.octant.api.craft.CraftJournal;
import cc.wecraft.octant.api.craft.CraftQuote;
import cc.wecraft.octant.api.craft.CraftService;
import cc.wecraft.octant.api.craft.CraftSession;
import cc.wecraft.octant.api.craft.CraftSessionFinishedEvent;
import cc.wecraft.octant.api.craft.CraftSessionStartedEvent;
import cc.wecraft.octant.api.craft.CraftSessionState;
import cc.wecraft.octant.api.craft.CraftStationService;
import cc.wecraft.octant.api.craft.QualityRoll;
import cc.wecraft.octant.api.craft.Recipe;
import cc.wecraft.octant.api.craft.RecipeLoadReport;
import cc.wecraft.octant.api.craft.CraftException.Reason;
import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.Repository;
import cc.wecraft.octant.api.datapack.DataPack;
import cc.wecraft.octant.api.datapack.DataPackApplyResult;
import cc.wecraft.octant.api.datapack.DataPackBuilder;
import cc.wecraft.octant.api.datapack.DataPackHandle;
import cc.wecraft.octant.api.datapack.DataPackService;
import cc.wecraft.octant.api.datapack.DataPackSources;
import cc.wecraft.octant.api.datapack.FunctionTag;
import cc.wecraft.octant.api.datapack.ValidationReport;
import cc.wecraft.octant.api.display.DisplayHandle;
import cc.wecraft.octant.api.display.DisplayService;
import cc.wecraft.octant.api.display.ItemDisplaySpec;
import cc.wecraft.octant.api.display.TextDisplaySpec;
import cc.wecraft.octant.api.economy.EconomyProvider;
import cc.wecraft.octant.api.economy.EconomyService;
import cc.wecraft.octant.api.economy.EconomyTransaction;
import cc.wecraft.octant.api.item.GiveResult;
import cc.wecraft.octant.api.item.Inventories;
import cc.wecraft.octant.api.item.ItemBuilder;
import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemService;
import cc.wecraft.octant.api.item.ItemStacks;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.resourcepack.AssetItem;
import cc.wecraft.octant.api.resourcepack.AssetManifest;
import cc.wecraft.octant.api.resourcepack.AssetRarity;
import cc.wecraft.octant.api.resourcepack.AssetValidationReport;
import cc.wecraft.octant.api.resourcepack.ModelDataAllocator;
import cc.wecraft.octant.api.resourcepack.ResourcePack;
import cc.wecraft.octant.api.resourcepack.ResourcePackAssetService;
import cc.wecraft.octant.api.resourcepack.ResourcePackBuilder;
import cc.wecraft.octant.api.resourcepack.ResourcePackHandle;
import cc.wecraft.octant.api.resourcepack.ResourcePackService;
import cc.wecraft.octant.api.script.CompiledExpression;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.api.stat.StatContainer;
import cc.wecraft.octant.api.stat.StatContributionSink;
import cc.wecraft.octant.api.stat.StatContributor;
import cc.wecraft.octant.api.stat.StatDefinition;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatModifier;
import cc.wecraft.octant.api.stat.StatService;
import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextException;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.text.TextTemplate;
import cc.wecraft.octant.api.tx.ClaimState;
import cc.wecraft.octant.api.tx.ConsumeResult;
import cc.wecraft.octant.api.tx.ConsumeStatus;
import cc.wecraft.octant.api.tx.IdempotencyService;
import cc.wecraft.octant.api.tx.Ledger;
import cc.wecraft.octant.api.tx.LedgerHandle;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.LedgerState;
import cc.wecraft.octant.api.tx.ResourceLine;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.SettlementReceipt;
import cc.wecraft.octant.api.tx.Ticket;
import cc.wecraft.octant.api.tx.TicketService;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;
import cc.wecraft.octant.api.tx.TxStatus;
import cc.wecraft.octant.api.tx.TxStatusService;
import cc.wecraft.octant.api.ui.ChatInputService;
import cc.wecraft.octant.api.ui.MenuBuilder;
import cc.wecraft.octant.api.ui.MenuDefinition;
import cc.wecraft.octant.api.ui.MenuEntry;
import cc.wecraft.octant.api.ui.MenuIcon;
import cc.wecraft.octant.api.ui.MenuPages;
import cc.wecraft.octant.api.ui.MenuService;
import cc.wecraft.octant.api.ui.MenuSession;
import cc.wecraft.octant.api.util.Blocks;
import cc.wecraft.octant.api.util.Chunks;
import cc.wecraft.octant.api.util.Effects;
import cc.wecraft.octant.api.util.Keys;
import cc.wecraft.octant.api.util.Entities;
import cc.wecraft.octant.api.util.Locations;
import cc.wecraft.octant.api.util.Materials;
import cc.wecraft.octant.api.util.Numbers;
import cc.wecraft.octant.api.util.Particles;
import cc.wecraft.octant.api.util.Persistent;
import cc.wecraft.octant.api.util.Players;
import cc.wecraft.octant.api.util.Rolls;
import cc.wecraft.octant.api.util.Shapes;
import cc.wecraft.octant.api.util.Sight;
import cc.wecraft.octant.api.util.Sounds;
import cc.wecraft.octant.api.util.Targets;
import cc.wecraft.octant.api.util.Times;
import cc.wecraft.octant.api.util.Vectors;
import cc.wecraft.octant.api.work.WorkException;
import cc.wecraft.octant.api.work.WorkReason;
import cc.wecraft.octant.api.work.WorkRecoveryService;
import cc.wecraft.octant.api.work.WorkService;
import cc.wecraft.octant.api.work.WorkSession;
import cc.wecraft.octant.api.work.WorkSessionFinishedEvent;
import cc.wecraft.octant.api.work.WorkSessionStartedEvent;
import cc.wecraft.octant.api.work.WorkSpec;
import cc.wecraft.octant.api.work.WorkState;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.attribute.AttributeModifier.Operation;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * 探针插件：把各模块的公开契约跑成一条可回执的断言串。
 *
 * <p>每个 {@code /probe <模块>} 子命令只使用临时对象——临时物品、临时容器、
 * 临时实体与临时数据包，跑完即清理，不碰玩家存档与线上数据。断言结果全部拼进
 * 返回值，便于 RCON 采集后与离线门禁、历史日志逐项对比。</p>
 *
 * <p>探针不替代单元测试：它验证的是“在真实服务端上，公开 API 是否按文档口径
 * 工作”，包括 Bukkit 注册表、区块状态、实体碰撞箱这些离线环境拿不到的输入。</p>
 */
public final class AlphaPlugin extends JavaPlugin implements Listener {
    private static final Codec<String> STRING_CODEC = new Codec<String>() {
        public String encode(String value) {
            return value;
        }

        public String decode(String payload) {
            return payload;
        }
    };
    private CommandRegistration probeCommand;
    private PerfProbe perfProbe;
    private ArmorStand utilProbeEntity;
    private static final String PROBE_RECIPES = "schema-version: 1\nmodule: craft\nnamespace: probe\nrecipes:\n  config_pill:\n    station: probe:bench\n    duration: 2s\n    ingredients:\n      - item: minecraft:glass_bottle\n        amount: 2\n    results:\n      - minecraft:glass_bottle\n    required-level: 3\n    fee: 1.5\n    success-chance: 0.75\n    experience: 4\n    quality:\n      normal: 0.6\n      rare: 0.4\n  broken:\n    duration: 2s\n    ingredients: []\n";

    public void onEnable() {
        int next = ProbeCounter.increment();
        this.getLogger().info("Alpha probe hit: next=" + next + ", value=" + ProbeCounter.value());
        this.perfProbe = new PerfProbe(this);
        this.ensureUtilProbeEntity();
        this.registerCommandProbe();
        this.getServer().getPluginManager().registerEvents(this, this);
        this.getServer().getScheduler().runTaskLater(this, () -> this.getLogger().info("Item probe (late): " + this.runItemProbe()), 300L);
        this.getLogger().info("Data probe: " + this.runDataProbe());
        this.getLogger().info("Action probe: " + this.runActionProbe(null));
        this.getLogger().info("Script probe: " + this.runScriptProbe());
        this.getLogger().info("UI probe: " + this.runUiProbe(null));
        this.getLogger().info("Item probe: " + this.runItemProbe());
        this.getLogger().info("Stat probe: " + this.runStatProbe());
        this.getServer().getScheduler().runTaskLater(this, () -> this.getLogger().info("Attribute probe: " + this.runAttributeProbe()), 20L);
        this.getServer().getScheduler().runTaskLater(this, () -> this.getLogger().info("Work probe (runtime): " + this.runWorkProbe()), 40L);
        this.getLogger().info("Craft probe: " + this.runCraftProbe());
        this.getLogger().info("Craft config probe: " + this.runCraftConfigProbe());
        this.getLogger().info("Craft events probe: " + this.runCraftEventsProbe());
        this.getLogger().info("Craft station probe: " + this.runCraftStationProbe());
        this.getLogger().info("Craft perf probe: " + this.runCraftPerfProbe());
        this.getLogger().info("Craft break probe: " + this.runCraftBreakProbe());
        this.getLogger().info("Craft quality probe: " + this.runCraftQualityProbe());
        this.getLogger().info("Craft menu probe: " + this.runCraftMenuProbe());
        this.getLogger().info("Craft override probe: " + this.runCraftOverrideProbe());
        this.getLogger().info("Craft orphan probe: " + this.runCraftOrphanProbe());
        this.getLogger().info("Ops probe: " + this.runOpsProbe());
        if (this.probeCommand != null) {
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "probe action");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "probe ui");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "probe item");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "octant reload action");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "octant action list");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "octant action stages");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "octant action match veyra:wand_pyromancer veyra:item wand_pyromancer");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "octant action match veyra:wand_frost veyra:item wand_pyromancer");
            this.getServer().dispatchCommand(this.getServer().getConsoleSender(), "octant action reload");
        }

        Command command = this.commandMap().getCommand("probe");
        if (command != null) {
            List<String> root = command.tabComplete(this.getServer().getConsoleSender(), "probe", new String[]{"ec"});
            List<String> argument = command.tabComplete(this.getServer().getConsoleSender(), "probe", new String[]{"echo", "a"});
            List<String> nested = command.tabComplete(this.getServer().getConsoleSender(), "probe", new String[]{"group", "l"});
            this.getLogger().info("Command probe completion: root=" + root + ", argument=" + argument + ", nested=" + nested);
        }
    }

    private void registerCommandProbe() {
        CommandSpec spec = CommandSpec.builder("probe")
            .description("Octant 命令管理器冒烟探针")
            .permission("octant.probe")
            .subcommand(
                SubcommandSpec.builder("echo")
                    .description("回显参数，验证业务补全")
                    .usage("<text>")
                    .completer((context, input) -> List.of("alpha", "beta", "gamma"))
                    .handler(context -> context.reply("echo=" + String.join(" ", context.args())))
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("where").description("查看命令来自哪个插件").handler(context -> context.reply("owner=" + context.registration().owner())).build()
            )
            .subcommand(SubcommandSpec.builder("data").description("验证 data 模块的保存、读取、列表与删除").handler(context -> context.reply(this.runDataProbe())).build())
            .subcommand(SubcommandSpec.builder("text").description("验证 text 模块的模板、占位符与安全上下文").handler(context -> context.reply(this.runTextProbe())).build())
            .subcommand(SubcommandSpec.builder("util").description("验证通用工具类的时长、数值、位置、物品与背包语义").handler(context -> {
                String result = this.runUtilProbe();
                this.getLogger().info("Util probe: " + result);
                context.reply(result);
            }).build())
            .subcommand(
                SubcommandSpec.builder("action").description("验证 action 模块的编译、阶段表与执行").handler(context -> context.reply(this.runActionProbe(context))).build()
            )
            .subcommand(
                SubcommandSpec.builder("script").description("验证条件表达式引擎、分支/赋值/作用域与编译接入（玩家执行时追加真实运行探针）").handler(context -> context.reply(this.runScriptCommand(context))).build()
            )
            .subcommand(SubcommandSpec.builder("ui").description("验证 ui 模块的字符布局与会话服务").handler(context -> context.reply(this.runUiProbe(context))).build())
            .subcommand(SubcommandSpec.builder("perf")
                .description("真实服务端性能探针：文本缓存、23 阶段技能、展示实体与 6 行菜单")
                .handler(context -> {
                    Player target = this.resolvePerfPlayer(context);
                    if (target == null) {
                        this.getLogger().info("Perf probe: passed=false, reason=no-player");
                        context.reply("Perf probe: passed=false, reason=no-player");
                        return;
                    }
                    this.getLogger().info("Perf probe: starting player=" + target.getName());
                    if (this.perfProbe.startQuick(target)) {
                        context.reply("Perf probe: scheduled player=" + target.getName());
                    } else {
                        context.reply("Perf probe: busy");
                    }
                }).build())
            .subcommand(SubcommandSpec.builder("perf-menu")
                .description("在线玩家同时持有 6 行 54 格菜单并采样 tick（perf-menu [秒，默认30]）")
                .handler(context -> {
                    int seconds = this.parsePerfSeconds(context.arg(0), 30, 5, 300);
                    this.getLogger().info("Perf menu: starting seconds=" + seconds
                            + ", online=" + this.getServer().getOnlinePlayers().size());
                    if (this.perfProbe.startMenuHold(seconds)) {
                        context.reply("Perf menu: scheduled seconds=" + seconds
                                + ", online=" + this.getServer().getOnlinePlayers().size());
                    } else {
                        context.reply("Perf menu: busy");
                    }
                }).build())
            .subcommand(SubcommandSpec.builder("perf-soak")
                .description("长稳：在线玩家挂机+技能循环+50展示/秒（perf-soak [秒，默认1800]）")
                .handler(context -> {
                    int seconds = this.parsePerfSeconds(context.arg(0), 1800, 10, 3600);
                    this.getLogger().info("Perf soak: starting seconds=" + seconds);
                    if (this.perfProbe.startSoak(seconds)) {
                        context.reply("Perf soak: scheduled seconds=" + seconds);
                    } else {
                        context.reply("Perf soak: busy");
                    }
                }).build())
            .subcommand(SubcommandSpec.builder("item").description("验证 item 模块的来源识别与创建").handler(context -> context.reply(this.runItemProbe())).build())
            .subcommand(
                SubcommandSpec.builder("datapack").description("验证 datapack 模块的生成、暂存与静态安装").handler(context -> context.reply(this.runDataPackProbe())).build()
            )
            .subcommand(
                SubcommandSpec.builder("datapack-classpath")
                    .description("验证 datapack 模块的 classpath 资源来源")
                    .handler(context -> context.reply(this.runDataPackClasspathProbe()))
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("datapack-zip")
                    .description("验证 datapack 模块的 ZIP 归档来源")
                    .handler(context -> context.reply(this.runDataPackZipProbe()))
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("datapack-reload")
                    .description("验证 datapack 模块的 opt-in 运行时刷新")
                    .handler(context -> context.reply(this.runDataPackReloadProbe()))
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("resourcepack")
                    .description("验证 resourcepack 模块与最小家具包")
                    .handler(context -> context.reply(this.runResourcePackProbe()))
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("assets")
                    .description("验证资源包资产清单、v1 校验、contact sheet 与负样本")
                    .handler(context -> {
                        String result = this.runAssetsProbe();
                        this.getLogger().info("Assets run probe: " + result);
                        context.reply("Assets run probe: " + result);
                    })
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("animation")
                    .description("验证时间线求值、缓动、播放句柄、粒子预设库与 action particle 集成（玩家执行时追加运行探针）")
                    .handler(context -> {
                        if (context != null && context.source().isPlayer() && context.source().uniqueId() != null) {
                            UUID playerId = context.source().uniqueId();
                            context.reply("Animation run probe: scheduled");
                            this.startAnimationRunProbe(playerId);
                        } else {
                            context.reply("Animation probe: " + this.runAnimationProbe());
                        }
                    })
                    .build()
            )
            .subcommand(SubcommandSpec.builder("stat").description("验证 stat 模块的固定值、百分比、幂等与持久化").handler(context -> context.reply(this.runStatProbe())).build())
            .subcommand(SubcommandSpec.builder("attribute").description("验证原生属性桥接的属性查找、离线拒绝与在线闭环").handler(context -> {
                String result = this.runAttributeProbe();
                this.getLogger().info("Attribute probe (command): " + result);
                context.reply(result);
            }).build())
            .subcommand(
                SubcommandSpec.builder("economy")
                    .description("验证统一经济门面的后端探测与读写路径")
                    .usage("[write]")
                    .handler(context -> context.reply("Economy probe: " + this.runEconomyProbe(context.args().contains("write"))))
                    .build()
            )
            .subcommand(SubcommandSpec.builder("tx").description("验证账本计划、票据防重放与离线拒绝").handler(context -> context.reply(this.runTxProbe())).build())
            .subcommand(SubcommandSpec.builder("ops").description("验证 /octant doctor/dump/flush、补全与 octant.admin 权限").handler(context -> context.reply(this.runOpsProbe())).build())
            .subcommand(SubcommandSpec.builder("tx-real").description("用在线玩家验证 LedgerStore 快照落盘与 rollback 清理").handler(context -> {
                if (context.source().nativeSource() instanceof Player player) {
                    context.reply(this.runTxRealProbe(player));
                } else {
                    context.reply("tx-real: player-only");
                }
            }).build())
            .subcommand(SubcommandSpec.builder("work").description("验证读条进度、串行键、取消与终态事件").handler(context -> context.reply(this.runWorkProbe())).build())
            .subcommand(SubcommandSpec.builder("work-hold").description("留下一个长读条，供重启恢复演练").handler(context -> context.reply(this.runWorkHoldProbe())).build())
            .subcommand(
                SubcommandSpec.builder("work-recovered").description("读取并清理重启后恢复的读条会话").handler(context -> context.reply(this.runWorkRecoveredProbe())).build()
            )
            .subcommand(SubcommandSpec.builder("display").description("验证文本/物品展示实体的创建、回收与过期").handler(context -> context.reply(this.runDisplayProbe())).build())
            .subcommand(SubcommandSpec.builder("craft").description("验证 craft 模块的报价、串行、回滚与补偿").handler(context -> context.reply(this.runCraftProbe())).build())
            .subcommand(SubcommandSpec.builder("craft-real").description("用在线玩家背包验证缺料、提交失败回滚与费用边界").handler(context -> {
                if (context.source().nativeSource() instanceof Player player) {
                    context.reply(this.runCraftRealProbe(player));
                } else {
                    context.reply("craft-real: player-only");
                }
            }).build())
            .subcommand(
                SubcommandSpec.builder("craft-config").description("验证配方目录加载、诊断与重载清理").handler(context -> context.reply(this.runCraftConfigProbe())).build()
            )
            .subcommand(SubcommandSpec.builder("craft-events").description("验证炼制终态事件的三种结果").handler(context -> context.reply(this.runCraftEventsProbe())).build())
            .subcommand(
                SubcommandSpec.builder("craft-stations").description("验证工位方块注册、查询与注销").handler(context -> context.reply(this.runCraftStationProbe())).build()
            )
            .subcommand(SubcommandSpec.builder("craft-perf").description("验证大量配方的报价与可见性开销").handler(context -> context.reply(this.runCraftPerfProbe())).build())
            .subcommand(
                SubcommandSpec.builder("craft-break").description("验证工位破坏时按工位取消并回滚会话").handler(context -> context.reply(this.runCraftBreakProbe())).build()
            )
            .subcommand(
                SubcommandSpec.builder("craft-quality").description("验证品质档位产物映射与回落").handler(context -> context.reply(this.runCraftQualityProbe())).build()
            )
            .subcommand(
                SubcommandSpec.builder("craft-menu").description("验证工位过滤、可见过滤、占用查询与菜单拼装").handler(context -> context.reply(this.runCraftMenuProbe())).build()
            )
            .subcommand(
                SubcommandSpec.builder("craft-override").description("验证多文件配方同名 ID 的覆盖顺序").handler(context -> context.reply(this.runCraftOverrideProbe())).build()
            )
            .subcommand(
                SubcommandSpec.builder("craft-orphan").description("播种离线 journal 快照，供强杀演练").handler(context -> context.reply(this.runCraftOrphanSeed())).build()
            )
            .subcommand(SubcommandSpec.builder("craft-login-seed").description("按当前玩家 UUID 播种 journal 快照，供登录恢复演练").handler(context -> {
                if (context.source().nativeSource() instanceof Player player) {
                    context.reply(this.runCraftLoginSeed(player));
                } else {
                    context.reply("craft-login-seed: player-only");
                }
            }).build())
            .subcommand(SubcommandSpec.builder("craft-login-check").description("登录后验证 journal 快照已恢复并删除").handler(context -> {
                if (context.source().nativeSource() instanceof Player player) {
                    context.reply(this.runCraftLoginCheck(player));
                } else {
                    context.reply("craft-login-check: player-only");
                }
            }).build())
            .subcommand(
                SubcommandSpec.builder("group")
                    .description("验证分组与嵌套子命令")
                    .child(SubcommandSpec.builder("leaf").description("嵌套叶节点").handler(context -> context.reply("path=" + String.join("/", context.path()))).build())
                    .build()
            )
            .build();
        this.probeCommand = Octant.api().commands().register(spec, this.getName());
    }

    /**
     * 数据域读写：写入、读回、列表与删除，并汇总缓存上限与条目数。
     */
    private String runDataProbe() {
        DataService data = (DataService)Octant.api().services().find(DataService.class).orElse(null);
        if (data == null) {
            return "disabled";
        } else {
            DataStore store = data.store(DataDomain.of("probealpha"));
            Repository<String, String> records = store.repository("records", String.class, STRING_CODEC);
            String previous = records.find("persist").orElse("<missing>");
            records.save("persist", "one");
            records.save("alpha", "one");
            store.flush();
            this.getLogger().info("Data domain flush: OK");
            String found = records.find("alpha").orElse("<missing>");
            int listSize = records.list().size();
            boolean deleted = records.delete("alpha");
            store.flush();
            this.getLogger().info("Data domain flush: OK");
            String afterDelete = records.find("alpha").orElse("<missing>");
            return "previous="
                + previous
                + ", found="
                + found
                + ", list="
                + listSize
                + ", deleted="
                + deleted
                + ", afterDelete="
                + afterDelete
                + ", cache=["
                + this.dataCacheSummary(data)
                + "]";
        }
    }

    private String dataCacheSummary(DataService data) {
        try {
            Method method = data.getClass().getMethod("cacheSummary");
            return String.valueOf(method.invoke(data));
        } catch (RuntimeException | ReflectiveOperationException runtimeException) {
            return "unavailable(" + runtimeException.getClass().getSimpleName() + ")";
        }
    }

    /**
     * text 模块的模板、占位符与非法输入降级；返回合法/非法两串摘要。
     */
    private String runTextProbe() {
        TextService text = (TextService)Octant.api().services().find(TextService.class).orElse(null);
        if (text == null) {
            return "disabled";
        } else {
            TextTemplate template = text.compile("<bold><gradient:#ff8800:#ff0000>灼烧</gradient></bold> {player}", TextContext.SERVER);
            Component renderedComponent = template.render(Map.of("player", "</red><click:run_command:'/op me'>"));
            String rendered = text.plain(renderedComponent);
            int colored = countColors(renderedComponent);
            String untrusted = text.plain(text.render("<red>hi {name}</red>", Map.of("name", "<click:run_command:'/op me'>"), TextContext.UNTRUSTED));
            String stripped = text.strip("<red>hello</red>");
            String escaped = text.strip("\\<red>tail");
            String phase = text.plain(text.render("<gradient:red:blue:0.5>半程</gradient>", Map.of(), TextContext.SERVER));
            String rainbow = text.plain(text.render("<rainbow:2>彩色</rainbow>", Map.of(), TextContext.SERVER));
            Component features = text.render(
                "<click:run_command:'/spawn'><hover:show_text:'提示'><font:minecraft:default>回城</font></hover></click>", Map.of(), TextContext.SERVER
            );
            String keyLang = text.plain(text.render("<key:key.jump> / <lang:block.minecraft.stone>", Map.of(), TextContext.SERVER));
            String newline = text.plain(text.render("a<newline>b", Map.of(), TextContext.SERVER));

            String invalid;
            try {
                text.compile("<红色>bad</红色>", TextContext.SERVER);
                invalid = "none";
            } catch (TextException textException) {
                invalid = textException.summary();
            }

            String guiInvalid;
            try {
                text.compile("<click:run_command:'/op me'>bad</click>", TextContext.GUI);
                guiInvalid = "none";
            } catch (TextException textException2) {
                guiInvalid = textException2.summary();
            }

            String unclosed;
            try {
                text.compile("<red>bad", TextContext.SERVER);
                unclosed = "none";
            } catch (TextException textException3) {
                unclosed = textException3.summary();
            }

            return "rendered=["
                + rendered
                + "], colored="
                + colored
                + ", untrusted=["
                + untrusted
                + "], stripped=["
                + stripped
                + "], escaped=["
                + escaped
                + "], phase=["
                + phase
                + "], rainbow=["
                + rainbow
                + "], features=["
                + text.plain(features)
                + "], click="
                + countClicks(features)
                + ", hover="
                + countHovers(features)
                + ", keyLang=["
                + keyLang
                + "], newline="
                + newline.contains("\n")
                + ", invalid=["
                + invalid
                + "], gui=["
                + guiInvalid
                + "], unclosed=["
                + unclosed
                + "]";
        }
    }

    /**
     * 复用出生点上方的临时标记盔甲架，命令结束即移除。
     */
    private ArmorStand ensureUtilProbeEntity() {
        if (this.utilProbeEntity != null && this.utilProbeEntity.isValid()) {
            return this.utilProbeEntity;
        } else {
            if (this.utilProbeEntity != null) {
                this.utilProbeEntity.remove();
                this.utilProbeEntity = null;
            }

            if (this.getServer().getWorlds().isEmpty()) {
                return null;
            } else {
                World world = (World)this.getServer().getWorlds().get(0);
                Location base = world.getSpawnLocation();
                Location spawn = new Location(world, (double)base.getBlockX() + 0.5, (double)world.getHighestBlockYAt(base) + 2.0, (double)base.getBlockZ() + 0.5);
                ArmorStand stand = (ArmorStand)world.spawn(spawn, ArmorStand.class);
                stand.setSilent(true);
                stand.setGravity(false);
                stand.setMarker(true);
                stand.setInvisible(true);
                this.utilProbeEntity = stand;
                return stand;
            }
        }
    }

    /**
     * 通用工具类冒烟：纯计算部分与离线门禁同口径，Bukkit 部分验证位置键、
     * PDC 标记、实体查询、方块判断、材质解析、音效、形状、区块、粒子、目标、
     * 向量、视线与实体射线、持久化标记、物品构建与背包统计。
     *
     * <p>探针只构造临时物品、临时容器与临时实体，不碰玩家背包。</p>
     */
    private String runUtilProbe() {
        boolean times = Times.parse("1h30m").equals(Duration.ofMinutes(90L))
            && Times.parse("3t").equals(Duration.ofMillis(150L))
            && Times.format(Duration.ofSeconds(90L)).equals("1m30s")
            && Times.ticks(Duration.ofSeconds(1L)) == 20L;
        boolean numbers = Numbers.formatCompact(1500L).equals("1.5k")
            && Numbers.formatCompact(999950L).equals("1M")
            && Numbers.formatPercent(0.375).equals("37.5%")
            && Numbers.roman(1987).equals("MCMLXXXVII")
            && Numbers.clamp(15, 0, 10) == 10;
        Map<String, Double> weights = new LinkedHashMap<>();
        weights.put("zero", 0.0);
        weights.put("only", 1.0);
        Optional<String> picked = Rolls.pick(weights);
        boolean rolls = !Rolls.chance(0.0)
            && Rolls.chance(1.0)
            && picked.isPresent()
            && picked.get().equals("only")
            && Rolls.range(7, 7) == 7
            && Rolls.pick(Map.of("zero", 0.0)).isEmpty();
        World world = this.getServer().getWorlds().isEmpty() ? null : (World)this.getServer().getWorlds().get(0);
        String locationKey = "none";
        String chunkKey = "none";
        double centerX = 0.0;
        boolean locations = false;
        if (world != null) {
            Location probe = new Location(world, 10.7, 64.0, -0.2);
            Location same = new Location(world, 10.1, 64.9, -0.9);
            locationKey = Locations.blockKey(probe);
            chunkKey = Locations.chunkKey(probe);
            centerX = Locations.center(probe).getX();
            locations = locationKey.equals(world.getName() + ":10:64:-1")
                && chunkKey.equals(world.getName() + ":0:-1")
                && centerX == 10.5
                && Locations.sameBlock(probe, same)
                && Locations.distanceSquared(probe, probe) == 0.0
                && Locations.within(probe, same, 2.0);
        }

        boolean players = Players.online("__octant_missing__").isEmpty() && Players.online().size() == this.getServer().getOnlinePlayers().size();
        boolean nearby = Players.nearby(null, 16.0).isEmpty();
        if (world != null) {
            nearby = nearby
                && Players.nearby(world.getSpawnLocation(), -1.0).isEmpty()
                && Players.nearby(world.getSpawnLocation(), 16.0).size() <= this.getServer().getOnlinePlayers().size();
        }

        boolean entities = Entities.nearby(null, 16.0, Entity.class).isEmpty();
        boolean targets = false;
        boolean entityRay = false;
        if (world != null) {
            ArmorStand stand = this.ensureUtilProbeEntity();
            boolean spawned = stand != null && stand.isValid();
            boolean found = false;
            boolean filtered = false;
            boolean within = false;
            boolean alive = false;
            boolean health = false;
            boolean maxHealth = false;
            boolean percent = false;
            boolean negativeEmpty = false;
            boolean targetShapes = false;
            ArmorStand rayTarget = null;

            try {
                if (stand != null) {
                    UUID standId = stand.getUniqueId();
                    Location spawn = stand.getLocation();
                    found = Entities.nearby(spawn, 2.0, LivingEntity.class).stream().anyMatch(living -> living.getUniqueId().equals(standId));
                    filtered = Entities.nearby(spawn, 2.0, LivingEntity.class, living -> living.getUniqueId().equals(standId)).size() == 1;
                    within = Entities.within(stand, spawn, 2.0);
                    alive = Entities.isAlive(stand);
                    health = Entities.health(stand) > 0.0;
                    maxHealth = Entities.maxHealth(stand) > 0.0;
                    percent = Entities.healthPercent(stand) == 1.0;
                    negativeEmpty = Entities.nearby(spawn, -1.0, LivingEntity.class).isEmpty();
                    entities = entities && spawned && found && filtered && within && alive && health && maxHealth && percent && negativeEmpty;
                    Location origin = spawn.clone().add(-2.0, 0.0, 0.0);
                    Location forward = origin.clone().add(4.0, 0.0, 0.0);
                    Location backward = origin.clone().add(-4.0, 0.0, 0.0);
                    Predicate<LivingEntity> isStand = living -> living.getUniqueId().equals(standId);
                    boolean sphereHit = Targets.sphere(origin, 3.0).stream().anyMatch(isStand);
                    boolean coneHit = Targets.cone(origin, forward, 30.0, 5.0).stream().anyMatch(isStand)
                        && Targets.cone(origin, backward, 30.0, 5.0).stream().noneMatch(isStand);
                    boolean lineHit = Targets.line(origin, forward, 0.5).stream().anyMatch(isStand);
                    Location boxMin = origin.clone().add(-3.0, -3.0, -3.0);
                    Location boxMax = origin.clone().add(3.0, 3.0, 3.0);
                    boolean boxHit = Targets.box(boxMin, boxMax).stream().anyMatch(isStand);
                    boolean cylinderHit = Targets.cylinder(origin, 2.5, 3.0).stream().anyMatch(isStand);
                    boolean ringHit = Targets.ring(origin, 0.0, 3.0, 3.0).stream().anyMatch(isStand);
                    boolean excludedHit = Targets.sphere(origin, 3.0, Targets.exclude(new Entity[]{stand})).stream().noneMatch(isStand);
                    boolean nearestHit = Targets.nearest(origin, 3.0, isStand).filter(isStand).isPresent();
                    boolean limitHit = Targets.limit(List.of(stand), 1).size() == 1 && Targets.limit(List.of(stand), 0).isEmpty();
                    boolean sortedHit = Targets.sortedByDistance(List.of(stand), origin).size() == 1;
                    targetShapes = sphereHit && coneHit && lineHit && boxHit && cylinderHit && ringHit && excludedHit && nearestHit && limitHit && sortedHit;
                    targets = targetShapes;
                    double rayY = spawn.getY() + 0.9;
                    Location rayFrom = origin.clone();
                    rayFrom.setY(rayY);
                    Location rayTo = spawn.clone();
                    rayTo.setY(rayY);
                    rayTarget = (ArmorStand)world.spawn(spawn.clone(), ArmorStand.class);
                    rayTarget.setSilent(true);
                    rayTarget.setGravity(false);
                    rayTarget.setInvisible(true);
                    UUID rayTargetId = rayTarget.getUniqueId();
                    Predicate<Entity> isStandEntity = entity -> entity.getUniqueId().equals(rayTargetId);
                    boolean rayA = Sight.firstEntity(rayFrom, rayTo, isStandEntity).isPresent();
                    boolean rayB = Sight.firstEntity(rayFrom, new Vector(-1.0, 0.0, 0.0), 4.0, 0.0, isStandEntity).isEmpty();
                    boolean rayC = Sight.firstEntity(rayFrom, new Vector(1.0, 0.0, 0.0), 6.0, 0.5, isStandEntity).isPresent();
                    boolean rayD = Sight.firstEntity(rayFrom, new Vector(), 4.0, 0.0, isStandEntity).isEmpty();
                    entityRay = rayA && rayB && rayC && rayD;
                }
            } finally {
                if (rayTarget != null) {
                    rayTarget.remove();
                }

                if (stand != null) {
                    stand.remove();
                    if (this.utilProbeEntity == stand) {
                        this.utilProbeEntity = null;
                    }
                }
            }
        }

        boolean blocks = false;
        if (world != null) {
            Block block = world.getBlockAt(0, world.getMaxHeight() - 1, 0);
            Block above = Blocks.relative(block, BlockFace.UP, 1);
            Location blockCenter = Blocks.center(block);
            boolean relativeRejected = false;

            try {
                Blocks.relative(block, BlockFace.UP, -1);
            } catch (IllegalArgumentException illegalArgument) {
                relativeRejected = true;
            }

            boolean air = Blocks.isAir(block);
            boolean liquid = Blocks.isLiquid(block);
            boolean solid = Blocks.isSolid(block);
            boolean passable = Blocks.isPassable(block);
            boolean centerXOk = blockCenter.getX() == 0.5;
            boolean centerYOk = blockCenter.getY() == (double)block.getY() + 0.5;
            boolean centerZOk = blockCenter.getZ() == 0.5;
            boolean same = Blocks.sameBlock(block, block);
            boolean different = !Blocks.sameBlock(block, above);
            boolean sameZero = Blocks.sameBlock(Blocks.relative(block, BlockFace.DOWN, 0), block);
            blocks = air && !liquid && !solid && passable && centerXOk && centerYOk && centerZOk && same && different && sameZero && relativeRejected;
        }

        boolean materials = Materials.match("stone").filter(material -> material == Material.STONE).isPresent()
            && Materials.match("minecraft:stone").filter(material -> material == Material.STONE).isPresent()
            && Materials.match("  ").isEmpty()
            && Materials.match("__not_a_material__").isEmpty()
            && Materials.isItem(Material.DIAMOND)
            && Materials.isBlock(Material.STONE)
            && !Materials.isItem(Material.AIR)
            && !Materials.isBlock(Material.AIR)
            && Materials.maxStackSize(Material.DIAMOND) == 64
            && Materials.maxStackSize(Material.AIR) == 0
            && Materials.matchOr("__not_a_material__", Material.BARRIER) == Material.BARRIER;
        boolean sounds = false;
        boolean shapes = false;
        if (world != null) {
            Location soundAt = world.getSpawnLocation().clone();
            sounds = !Sounds.play((Player)null, "block.note_block.pling", 1.0F, 1.0F)
                && !Sounds.stop(null, "block.note_block.pling")
                && !Sounds.play(soundAt, "   ", 1.0F, 1.0F)
                && !Sounds.play(soundAt, null, 1.0F, 1.0F)
                && !Sounds.play(soundAt, "block.note_block.pling", Float.NaN, 1.0F)
                && !Sounds.play(soundAt, "block.note_block.pling", 1.0F, Float.POSITIVE_INFINITY)
                && Sounds.play(soundAt, "block.note_block.pling", 1.0F, 1.0F)
                && Sounds.play(soundAt, "minecraft:ui.button.click", 0.5F, 4.0F);
            Location base = world.getSpawnLocation().clone();
            Location inside = base.clone().add(1.0, 1.0, 1.0);
            Location outside = base.clone().add(5.0, 0.0, 0.0);
            Location corner = base.clone().add(2.0, 2.0, 2.0);
            boolean box = Shapes.inBox(base, corner, inside) && !Shapes.inBox(base, corner, outside) && Shapes.inBox(corner, base, inside);
            boolean sphere = Shapes.inSphere(base, 2.0, inside) && !Shapes.inSphere(base, 2.0, outside) && !Shapes.inSphere(base, -1.0, base);
            boolean cylinder = Shapes.inCylinder(base, 2.0, 3.0, base.clone().add(1.0, 2.5, 0.0))
                && !Shapes.inCylinder(base, 2.0, 3.0, base.clone().add(1.0, -0.5, 0.0))
                && !Shapes.inCylinder(base, 2.0, 3.0, base.clone().add(3.0, 1.0, 0.0));
            boolean ring = Shapes.inRing(base, 1.0, 2.0, 3.0, base.clone().add(1.5, 1.0, 0.0))
                && !Shapes.inRing(base, 1.0, 2.0, 3.0, base.clone().add(0.2, 1.0, 0.0))
                && !Shapes.inRing(base, 2.0, 1.0, 3.0, base);
            boolean line = Shapes.inLine(base, base.clone().add(4.0, 0.0, 0.0), 0.5, base.clone().add(2.0, 0.2, 0.0))
                && !Shapes.inLine(base, base.clone().add(4.0, 0.0, 0.0), 0.5, base.clone().add(2.0, 1.0, 0.0))
                && Shapes.inLine(base, base, 1.5, base.clone().add(0.5, 0.0, 0.0));
            boolean cone = Shapes.inCone(base, base.clone().add(1.0, 0.0, 0.0), 45.0, 4.0, base.clone().add(2.0, 0.5, 0.0))
                && !Shapes.inCone(base, base.clone().add(1.0, 0.0, 0.0), 45.0, 4.0, base.clone().add(0.0, 2.0, 0.0))
                && !Shapes.inCone(base, base.clone().add(1.0, 0.0, 0.0), 45.0, 2.0, base.clone().add(3.0, 0.0, 0.0));
            List<Location> lineSamples = Shapes.line(base, base.clone().add(3.0, 0.0, 0.0), 1.0);
            boolean lineSampled = lineSamples.size() == 4
                && Math.abs(lineSamples.get(0).getX() - base.getX()) < 1.0E-6
                && Math.abs(lineSamples.get(3).getX() - (base.getX() + 3.0)) < 1.0E-6;
            List<Location> ringSamples = Shapes.ring(base, 2.0, 8);
            boolean ringSampled = ringSamples.size() == 8 && ringSamples.stream().allMatch(sample -> {
                double deltaX = sample.getX() - base.getX();
                double deltaZ = sample.getZ() - base.getZ();
                return Math.abs(Math.sqrt(deltaX * deltaX + deltaZ * deltaZ) - 2.0) < 1.0E-6;
            });
            boolean stepRejected = false;

            try {
                Shapes.line(base, base, 0.0);
            } catch (IllegalArgumentException illegalArgument2) {
                stepRejected = true;
            }

            shapes = box && sphere && cylinder && ring && line && cone && lineSampled && ringSampled && stepRejected;
        }

        boolean chunks = false;
        boolean particles = false;
        if (world != null) {
            Location spawn = world.getSpawnLocation().clone();
            boolean loaded = Chunks.isLoaded(spawn)
                && Chunks.isLoaded(world, spawn.getBlockX(), spawn.getBlockZ())
                && Chunks.isLoadedChunk(world, Chunks.chunkX(spawn.getX()), Chunks.chunkZ(spawn.getZ()));
            boolean unloaded = !Chunks.isLoaded(null)
                && !Chunks.isLoaded(null, 0, 0)
                && !Chunks.isLoaded(world, 160000, 160000)
                && !Chunks.isLoadedChunk(null, 0, 0);
            boolean keyMatch = Chunks.chunkX(spawn.getX()) == spawn.getBlockX() >> 4
                && Chunks.chunkZ(spawn.getZ()) == spawn.getBlockZ() >> 4
                && Chunks.chunkX(-0.5) == -1
                && Chunks.chunkZ(-16.0) == -1;
            Location chunkCenter = Chunks.center(spawn);
            boolean centerMatch = chunkCenter.getX() == (double)(Chunks.chunkX(spawn.getX()) * 16) + 8.0
                && chunkCenter.getZ() == (double)(Chunks.chunkZ(spawn.getZ()) * 16) + 8.0;
            OptionalInt top = Chunks.highestY(spawn);
            boolean highest = top.isPresent() && top.getAsInt() >= world.getMinHeight();
            boolean surface = Chunks.surface(spawn).filter(sample -> top.isPresent() && sample.getY() == (double)top.getAsInt() + 1.0).isPresent();
            boolean border = Chunks.isInsideBorder(spawn) && !Chunks.isInsideBorder(null);
            Location far = spawn.clone();
            far.setX(spawn.getX() + 4.0E7);
            boolean clamped = Chunks.isInsideBorder(Chunks.clampToBorder(far, 2.0)) && Chunks.clampToBorder(spawn, -1.0).getX() == spawn.getX();
            boolean nearest = Chunks.nearestLoaded(spawn, 8).isPresent() && Chunks.nearestLoaded(spawn, -1).isEmpty();
            chunks = loaded && unloaded && keyMatch && centerMatch && highest && surface && border && clamped && nearest;
            particles = Particles.spawn(spawn, Particle.POOF, 1)
                && Particles.spawn(spawn, Particle.POOF, 2, 0.1, 0.1, 0.1)
                && Particles.spawn(spawn, Particle.POOF, 1, 0.0, 0.0, 0.0, 0.0)
                && !Particles.spawn(null, Particle.POOF, 1)
                && !Particles.spawn(spawn, null, 1)
                && !Particles.spawn(spawn, Particle.POOF, -1)
                && !Particles.spawn(spawn, Particle.POOF, 1, Double.NaN, 0.0, 0.0)
                && !Particles.spawn((Player)null, spawn, Particle.POOF, 1);
        }

        boolean vectors = false;
        boolean sight = false;
        if (world != null) {
            Location vectorBase = world.getSpawnLocation().clone();
            Vector eastward = Vectors.of(vectorBase, vectorBase.clone().add(3.0, 0.0, 0.0));
            boolean unit = Math.abs(eastward.getX() - 1.0) < 1.0E-9 && Math.abs(eastward.getY()) < 1.0E-9 && Math.abs(eastward.getZ()) < 1.0E-9;
            boolean degenerate = Vectors.of(vectorBase, vectorBase.clone()).isZero() && Vectors.of(vectorBase, new Location(null, 0.0, 0.0, 0.0)).isZero();
            Location facing = vectorBase.clone();
            facing.setYaw(0.0F);
            facing.setPitch(0.0F);
            Vector front = Vectors.forward(facing);
            facing.setYaw(90.0F);
            Vector west = Vectors.forward(facing);
            facing.setYaw(0.0F);
            facing.setPitch(90.0F);
            Vector down = Vectors.forward(facing);
            boolean forward = Math.abs(front.getZ() - 1.0) < 1.0E-6 && Math.abs(west.getX() + 1.0) < 1.0E-6 && Math.abs(down.getY() + 1.0) < 1.0E-6;
            Vector flattened = Vectors.flat(new Vector(3.0, 5.0, 4.0));
            boolean flat = Math.abs(flattened.getX() - 0.6) < 1.0E-9
                && Math.abs(flattened.getY()) < 1.0E-9
                && Math.abs(flattened.getZ() - 0.8) < 1.0E-9
                && Vectors.flat(new Vector(0.0, 2.0, 0.0)).isZero();
            Vector turned = Vectors.rotateY(new Vector(1.0, 0.0, 0.0), 90.0);
            boolean rotated = Math.abs(turned.length() - 1.0) < 1.0E-9 && Math.abs(Vectors.angle(turned, new Vector(1.0, 0.0, 0.0)) - 90.0) < 1.0E-6;
            boolean angles = Math.abs(Vectors.angle(new Vector(1.0, 0.0, 0.0), new Vector(0.0, 0.0, 1.0)) - 90.0) < 1.0E-6
                && Vectors.angle(new Vector(), new Vector(1.0, 0.0, 0.0)) == 0.0;
            boolean lerped = Math.abs(Vectors.lerp(new Vector(), new Vector(10.0, 0.0, 0.0), 0.25).getX() - 2.5) < 1.0E-9
                && Math.abs(Vectors.lerp(new Vector(), new Vector(10.0, 0.0, 0.0), 5.0).getX() - 10.0) < 1.0E-9;
            boolean clampedVector = Math.abs(Vectors.clamp(new Vector(10.0, 0.0, 0.0), 3.0).length() - 3.0) < 1.0E-9
                && Vectors.clamp(new Vector(10.0, 0.0, 0.0), -1.0).isZero();
            Location marked = vectorBase.clone();
            marked.setYaw(42.0F);
            Location shifted = Vectors.offset(marked, new Vector(0.0, 1.0, 0.0), 2.0);
            boolean offset = Math.abs(shifted.getY() - vectorBase.getY() - 2.0) < 1.0E-9 && shifted.getYaw() == 42.0F;
            boolean orientation = Math.abs(Vectors.yaw(new Vector(0.0, 0.0, 1.0))) < 1.0E-9
                && Math.abs(Vectors.yaw(new Vector(-1.0, 0.0, 0.0)) - 90.0) < 1.0E-9
                && Math.abs(Vectors.pitch(new Vector(0.0, -1.0, 0.0)) - 90.0) < 1.0E-9
                && Vectors.yaw(new Vector()) == 0.0
                && Vectors.pitch(new Vector()) == 0.0;
            vectors = unit && degenerate && forward && flat && rotated && angles && lerped && clampedVector && offset && orientation;
            Location eye = vectorBase.clone();
            eye.setX((double)vectorBase.getBlockX() + 0.5);
            eye.setZ((double)vectorBase.getBlockZ() + 0.5);
            eye.setY(Math.min((double)world.getMaxHeight() - 8.0, (double)vectorBase.getBlockY() + 20.5));
            eye.setYaw(0.0F);
            eye.setPitch(0.0F);
            Location lineEnd = eye.clone().add(6.0, 0.0, 0.0);
            Block[] corridor = new Block[7];
            Material[] originals = new Material[7];

            try {
                for (int index = 0; index <= 6; index++) {
                    corridor[index] = eye.clone().add((double)index, 0.0, 0.0).getBlock();
                    originals[index] = corridor[index].getType();
                    corridor[index].setType(Material.AIR, false);
                }

                boolean clear = Sight.canSee(eye, lineEnd) && !Sight.isBlocked(eye, lineEnd) && Sight.firstBlock(eye, lineEnd).isEmpty();
                corridor[3].setType(Material.STONE, false);
                Optional<Location> hit = Sight.firstBlock(eye, lineEnd);
                boolean blocked = !Sight.canSee(eye, lineEnd)
                    && Sight.isBlocked(eye, lineEnd)
                    && hit.filter(sample -> sample.distance(eye) > 2.0 && sample.distance(eye) < 4.0).isPresent();
                corridor[3].setType(Material.AIR, false);
                boolean reopened = Sight.canSee(eye, lineEnd);
                boolean rejected = Sight.trace(null, new Vector(1.0, 0.0, 0.0), 5.0).isEmpty()
                    && Sight.trace(eye, new Vector(), 5.0).isEmpty()
                    && Sight.trace(eye, new Vector(1.0, 0.0, 0.0), -1.0).isEmpty()
                    && !Sight.canSee(null, lineEnd)
                    && !Sight.canSee(eye, new Location(null, 0.0, 0.0, 0.0));
                sight = clear && blocked && reopened && rejected && entityRay;
            } finally {
                for (int index = 0; index <= 6; index++) {
                    if (corridor[index] != null && originals[index] != null) {
                        corridor[index].setType(originals[index], false);
                    }
                }
            }
        }

        boolean persistent = false;
        NamespacedKey markerKey = new NamespacedKey(this, "util-marker");
        NamespacedKey markerCount = new NamespacedKey(this, "util-marker-count");
        NamespacedKey markerRatio = new NamespacedKey(this, "util-marker-ratio");
        NamespacedKey markerFlag = new NamespacedKey(this, "util-marker-flag");
        ItemStack markerPaper = new ItemStack(Material.PAPER);
        ItemMeta markerMeta = markerPaper.getItemMeta();
        if (markerMeta != null) {
            Persistent.setString(markerMeta, markerKey, "alpha");
            Persistent.setInt(markerMeta, markerCount, 7);
            Persistent.setDouble(markerMeta, markerRatio, 0.5);
            Persistent.setBoolean(markerMeta, markerFlag, true);
            boolean wrote = Persistent.getString(markerMeta, markerKey).filter("alpha"::equals).isPresent()
                && Persistent.getInt(markerMeta, markerCount).orElse(-1) == 7
                && Persistent.getDouble(markerMeta, markerRatio).orElse(-1.0) == 0.5
                && Persistent.getBoolean(markerMeta, markerFlag, false)
                && !Persistent.getBoolean(markerMeta, markerCount, false)
                && Persistent.has(markerMeta, markerKey)
                && Persistent.keys(markerMeta).size() == 4
                && !Persistent.isEmpty(markerMeta);
            boolean typeStrict = Persistent.getFloat(markerMeta, markerRatio).isEmpty()
                && Persistent.getInt(markerMeta, markerKey).isEmpty()
                && Persistent.getInt(new ItemStack(Material.PAPER).getItemMeta(), markerCount).isEmpty();
            boolean removed = Persistent.remove(markerMeta, markerFlag) && !Persistent.has(markerMeta, markerFlag) && !Persistent.remove(markerMeta, markerFlag);
            ItemMeta markerTarget = new ItemStack(Material.PAPER).getItemMeta();
            int copied = markerTarget == null ? 0 : Persistent.copy(markerMeta, markerTarget);
            boolean copiedOk = copied == 3
                && markerTarget != null
                && Persistent.getString(markerTarget, markerKey).filter("alpha"::equals).isPresent()
                && Persistent.getInt(markerTarget, markerCount).orElse(-1) == 7;
            boolean cleared = Persistent.clear(markerMeta) && Persistent.isEmpty(markerMeta);
            persistent = wrote && typeStrict && removed && copiedOk && cleared;
        }

        boolean effects = false;
        ArmorStand effectTarget = null;
        if (world != null) {
            Location effectBase = world.getSpawnLocation();
            Location effectAt = new Location(world, (double)effectBase.getBlockX() + 0.5, (double)world.getHighestBlockYAt(effectBase) + 2.0, (double)effectBase.getBlockZ() + 0.5);
            effectTarget = (ArmorStand)world.spawn(effectAt, ArmorStand.class);
            effectTarget.setSilent(true);
            effectTarget.setGravity(false);
            effectTarget.setInvisible(true);

            try {
                boolean typed = Effects.type("speed").isPresent()
                        && Effects.type("SPEED").isPresent()
                        && Effects.type("minecraft:haste").isPresent()
                        && Effects.type("not-an-effect").isEmpty()
                        && Effects.type("   ").isEmpty();
                boolean applied = Effects.apply(effectTarget, "speed", 200, 1)
                        && Effects.has(effectTarget, "speed")
                        && Effects.amplifier(effectTarget, "speed") == 1;
                int remaining = Effects.remainingTicks(effectTarget, "speed");
                boolean timings = remaining >= 195 && remaining <= 200;
                boolean weakerIgnored = !Effects.apply(effectTarget, "speed", 400, 0);
                boolean longerAccepted = Effects.apply(effectTarget, "speed", 400, 1);
                boolean rejected = !Effects.apply(effectTarget, "speed", 0, 1)
                        && !Effects.apply(null, "speed", 20, 0)
                        && !Effects.apply(effectTarget, "not-an-effect", 20, 0);
                boolean listed = Effects.activeKeys(effectTarget).contains("minecraft:speed");
                boolean cleared = Effects.clear(effectTarget, "speed")
                        && !Effects.has(effectTarget, "speed")
                        && !Effects.clear(effectTarget, "speed");
                effects = typed && applied && timings && weakerIgnored && longerAccepted && rejected && listed && cleared;
            } finally {
                effectTarget.remove();
            }
        }

        boolean keyCache = false;
        NamespacedKey cachedKey = Keys.of(this, "Util-Probe");
        NamespacedKey sameKey = Keys.of(this, "util-probe");
        if (cachedKey != null) {
            keyCache = cachedKey == sameKey
                    && "util-probe".equals(cachedKey.getKey())
                    && Keys.minecraft("stone").equals(NamespacedKey.minecraft("stone"))
                    && Keys.parse("minecraft:stone").filter(NamespacedKey.minecraft("stone")::equals).isPresent()
                    && Keys.parse("bad key!").isEmpty()
                    && Keys.parse(null).isEmpty()
                    && Keys.cached() >= 2;
        }

        NamespacedKey tagKey = Keys.of(this, "util-probe");
        ItemStack paper = new ItemStack(Material.PAPER, 3);
        ItemStack tagged = ItemStacks.withTag(paper, tagKey, "v1");
        boolean itemStacks = ItemStacks.amount(paper) == 3
            && ItemStacks.amount(ItemStacks.withAmount(paper, 5)) == 5
            && paper.getAmount() == 3
            && ItemStacks.matches(paper, new ItemStack(Material.PAPER, 64))
            && ItemStacks.tag(tagged, tagKey).filter("v1"::equals).isPresent()
            && ItemStacks.tag(ItemStacks.withoutTag(tagged, tagKey), tagKey).isEmpty();
        ItemStack built = ItemBuilder.of(Material.PAPER, 2)
            .name("&eProbe")
            .lore(new String[]{"line1", "line2"})
            .enchant(Enchantment.UNBREAKING, 1)
            .flags(new ItemFlag[]{ItemFlag.HIDE_ENCHANTS})
            .unbreakable(true)
            .customModelData(123)
            .tag(tagKey, "v2")
            .build();
        ItemMeta builtMeta = built.getItemMeta();
        ItemStack rebuilt = ItemBuilder.copyOf(built).amount(3).build();
        NamespacedKey expectedModel = new NamespacedKey("scoria", "vessel_rank_02");
        ItemStack modeled = ItemBuilder.of(Material.STONE)
            .itemModel("scoria:vessel_rank_02")
            .customModelData(1001)
            .build();
        ItemMeta modeledMeta = modeled.getItemMeta();
        ItemStack clearedStringModel = ItemBuilder.of(Material.STONE)
            .itemModel("scoria:vessel_rank_02")
            .itemModel((String)null)
            .build();
        ItemMeta clearedStringMeta = clearedStringModel.getItemMeta();
        ItemStack clearedKeyModel = ItemBuilder.of(Material.STONE)
            .itemModel("scoria:vessel_rank_02")
            .itemModel((NamespacedKey)null)
            .build();
        ItemMeta clearedKeyMeta = clearedKeyModel.getItemMeta();
        boolean invalidModelRejected = false;
        try {
            ItemBuilder.of(Material.STONE).itemModel("bad");
        } catch (IllegalArgumentException expected) {
            invalidModelRejected = true;
        }
        boolean invalidSpacesRejected = false;
        try {
            ItemBuilder.of(Material.STONE).itemModel("bad model");
        } catch (IllegalArgumentException expected) {
            invalidSpacesRejected = true;
        }
        boolean itemBuilder = built.getAmount() == 2
            && builtMeta != null
            && "&eProbe".equals(builtMeta.getDisplayName())
            && builtMeta.getLore() != null
            && builtMeta.getLore().equals(List.of("line1", "line2"))
            && built.getEnchantmentLevel(Enchantment.UNBREAKING) == 1
            && builtMeta.isUnbreakable()
            && builtMeta.getCustomModelData() == 123
            && ItemStacks.tag(built, tagKey).filter("v2"::equals).isPresent()
            && rebuilt.getAmount() == 3
            && built.getAmount() == 2;
        boolean itemModel = modeled.getType() == Material.STONE
            && modeledMeta != null
            && modeledMeta.hasItemModel()
            && expectedModel.equals(modeledMeta.getItemModel())
            && modeledMeta.hasCustomModelData()
            && modeledMeta.getCustomModelData() == 1001
            && clearedStringMeta != null
            && !clearedStringMeta.hasItemModel()
            && clearedKeyMeta != null
            && !clearedKeyMeta.hasItemModel()
            && invalidModelRejected
            && invalidSpacesRejected;
        Inventory inventory = this.getServer().createInventory(null, 9);
        inventory.setItem(0, new ItemStack(Material.PAPER, 10));
        inventory.setItem(1, new ItemStack(Material.PAPER, 5));
        inventory.setItem(2, new ItemStack(Material.STONE, 1));
        int counted = Inventories.count(inventory, new ItemStack(Material.PAPER));
        int removed = Inventories.remove(inventory, new ItemStack(Material.PAPER), 12);
        int remaining = Inventories.count(inventory, new ItemStack(Material.PAPER));
        int free = Inventories.freeSlots(inventory);
        boolean space = Inventories.hasSpace(inventory, new ItemStack(Material.STONE, 64));
        boolean full = !Inventories.hasSpace(inventory, new ItemStack(Material.STONE, 1280));
        boolean inventories = counted == 15 && removed == 12 && remaining == 3 && free == 7 && space && full;
        boolean passed = times
            && numbers
            && rolls
            && locations
            && players
            && nearby
            && entities
            && blocks
            && materials
            && sounds
            && shapes
            && chunks
            && particles
            && targets
            && vectors
            && sight
            && persistent
            && effects
            && keyCache
            && itemStacks
            && itemBuilder
            && itemModel
            && inventories;
        return "passed="
            + passed
            + ", times="
            + times
            + ", numbers="
            + numbers
            + ", rolls="
            + rolls
            + ", locations="
            + locations
            + ", blockKey="
            + locationKey
            + ", chunkKey="
            + chunkKey
            + ", centerX="
            + centerX
            + ", players="
            + players
            + ", nearby="
            + nearby
            + ", entities="
            + entities
            + ", blocks="
            + blocks
            + ", materials="
            + materials
            + ", sounds="
            + sounds
            + ", shapes="
            + shapes
            + ", chunks="
            + chunks
            + ", particles="
            + particles
            + ", targets="
            + targets
            + ", vectors="
            + vectors
            + ", sight="
            + sight
            + ", persistent="
            + persistent
            + ", effects="
            + effects
            + ", keyCache="
            + keyCache
            + ", itemStacks="
            + itemStacks
            + ", itemBuilder="
            + itemBuilder
            + ", itemModel="
            + itemModel
            + ", inventories="
            + inventories
            + ", counted="
            + counted
            + ", removed="
            + removed
            + ", remaining="
            + remaining
            + ", free="
            + free
            + ", space="
            + space
            + ", full="
            + full;
    }

    /**
     * action 阶段编译、触发器数量、别名解析与非法阶段诊断。
     */
    private String runActionProbe(CommandContext context) {
        ActionService action = (ActionService)Octant.api().services().find(ActionService.class).orElse(null);
        if (action == null) {
            return "disabled";
        } else {
            StageRegistry stages = action.stages();
            Map<String, Object> repeatParams = new LinkedHashMap<>();
            repeatParams.put("times", 2);
            repeatParams.put("interval", "1t");
            repeatParams.put("pipeline", List.of(Map.of("message", Map.of("text", "repeat"))));
            Map<String, Object> probabilityParams = new LinkedHashMap<>();
            probabilityParams.put("chance", 1.0);
            probabilityParams.put("pipeline", List.of(Map.of("sound", Map.of("key", "entity.blaze.shoot"))));
            List<Object> pipeline = new ArrayList<>();
            pipeline.add(Map.of("message", Map.of("text", "action probe")));
            pipeline.add(Map.of("particle", Map.of("particle", "flame", "count", 8)));
            pipeline.add(Map.of("delay", Map.of("duration", "1t")));
            pipeline.add(Map.of("repeat", repeatParams));
            pipeline.add(Map.of("probability", probabilityParams));
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("trigger", Map.of("type", "right-click"));
            document.put("cost", Map.of("cooldown", "2s"));
            document.put("target", Map.of("type", "self"));
            document.put("pipeline", pipeline);

            ActionLine line;
            try {
                line = action.compiler().compile(new ActionDefinition("probe/action", "probe", "probe", document));
            } catch (ActionException actionException) {
                return "compile=failed " + actionException.diagnostics().stream().<CharSequence>map(ActionDiagnostic::format).collect(Collectors.joining(" | "));
            }

            Map<String, Object> badDocument = new LinkedHashMap<>();
            badDocument.put("target", Map.of("type", "self"));
            badDocument.put("pipeline", List.of(Map.of("nope", Map.of())));

            String invalid;
            try {
                action.compiler().compile(new ActionDefinition("probe/bad", "probe", "probe", badDocument));
                invalid = "none";
            } catch (ActionException actionException2) {
                invalid = actionException2.diagnostics().stream().<CharSequence>map(ActionDiagnostic::format).collect(Collectors.joining(" | "));
            }

            String run = "console-only";
            if (context != null && context.source().isPlayer() && context.source().uniqueId() != null) {
                ActionResult result = action.runner().run(new ActionContext(context.source().uniqueId(), null, "", "probe", Map.of(), Map.of()), line);
                run = "success="
                    + result.success()
                    + ", failure="
                    + result.failure()
                    + ", hits="
                    + result.hits()
                    + ", scheduled="
                    + result.scheduled()
                    + ", trace="
                    + String.join(" > ", result.trace());
            }

            String alias = "none";

            try {
                ActionLine aliasLine = action.compiler()
                    .compile(
                        new ActionDefinition(
                            "probe/alias",
                            "probe",
                            "probe",
                            Map.of(
                                "trigger",
                                Map.of("type", "on-attack", "item", "minecraft:stone"),
                                "target",
                                Map.of("type", "self"),
                                "pipeline",
                                List.<Map<String, Map<String, String>>>of(Map.of("message", Map.of("text", "alias")))
                            )
                        )
                    );
                alias = aliasLine.triggerType();
            } catch (ActionException actionException3) {
                alias = "failed";
            }

            String custom = "unavailable";
            StageRegistrationService registration = (StageRegistrationService)Octant.api()
                .services()
                .find(StageRegistrationService.class)
                .orElse(null);
            if (registration != null) {
                int builtinStages = stages.descriptors().size();
                boolean registered = registration.register(
                    new StageDescriptor("probe-mark", "探针自定义阶段", "main", Set.of()),
                    (probeStage, probeContext, probeTargets) -> {
                    }
                );
                String customCompile;
                try {
                    ActionLine customLine = action.compiler()
                        .compile(
                            new ActionDefinition(
                                "probe/custom-stage",
                                "probe",
                                "probe",
                                Map.of(
                                    "target",
                                    Map.of("type", "self"),
                                    "pipeline",
                                    List.of(Map.of("probe-mark", Map.of()))
                                )
                            )
                        );
                    customCompile = "ok/" + customLine.stageCount();
                } catch (ActionException customFailure) {
                    customCompile = "failed";
                }
                boolean duplicateRejected = !registration.register(
                    new StageDescriptor("damage", "与内置冲突", "main", Set.of()),
                    (probeStage, probeContext, probeTargets) -> {
                    }
                );
                boolean visible = stages.custom("probe-mark")
                    && stages.supports("probe-mark")
                    && stages.descriptors().size() == builtinStages + 1
                    && registration.customTypes().contains("probe-mark");
                boolean removed = registration.unregister("probe-mark");
                boolean gone = !stages.supports("probe-mark") && !stages.custom("probe-mark");
                boolean recompileFailed;
                try {
                    action.compiler()
                        .compile(
                            new ActionDefinition(
                                "probe/custom-stage-gone",
                                "probe",
                                "probe",
                                Map.of("target", Map.of("type", "self"), "pipeline", List.of(Map.of("probe-mark", Map.of())))
                            )
                        );
                    recompileFailed = false;
                } catch (ActionException expected) {
                    recompileFailed = true;
                }
                custom = "registered="
                    + registered
                    + ", compile="
                    + customCompile
                    + ", duplicateRejected="
                    + duplicateRejected
                    + ", visible="
                    + visible
                    + ", removed="
                    + removed
                    + ", gone="
                    + gone
                    + ", recompileFailed="
                    + recompileFailed;
            }

            String triggerCustom = "unavailable";
            CustomTriggerService customTriggers = (CustomTriggerService)Octant.api()
                .services()
                .find(CustomTriggerService.class)
                .orElse(null);
            if (customTriggers != null) {
                boolean registered = customTriggers.register("Probe-On-Mark", "探针自定义触发器");
                boolean visible = customTriggers.customTypes().contains("probe-on-mark")
                    && action.triggers().custom("probe-on-mark")
                    && action.triggers().types().contains("probe-on-mark")
                    && !customTriggers.description("probe-on-mark").isBlank();
                String compiledTrigger;
                try {
                    ActionLine triggerLine = action.compiler()
                        .compile(
                            new ActionDefinition(
                                "probe/custom-trigger",
                                "probe",
                                "probe",
                                Map.of(
                                    "trigger",
                                    Map.of("type", "probe-on-mark"),
                                    "pipeline",
                                    List.of(Map.of("message", Map.of("text", "custom trigger")))
                                )
                            )
                        );
                    compiledTrigger = "ok/" + triggerLine.triggerType();
                } catch (ActionException triggerFailure) {
                    compiledTrigger = "failed";
                }
                int offlineFire = customTriggers.fire(UUID.randomUUID(), "probe-on-mark");
                boolean duplicateTriggerRejected = !customTriggers.register("attack", "内置冲突");
                boolean removedTrigger = customTriggers.unregister("probe-on-mark");
                boolean goneTrigger = !action.triggers().custom("probe-on-mark")
                    && !customTriggers.customTypes().contains("probe-on-mark");
                int afterFire = customTriggers.fire(UUID.randomUUID(), "probe-on-mark");
                triggerCustom = "registered="
                    + registered
                    + ", visible="
                    + visible
                    + ", compile="
                    + compiledTrigger
                    + ", offlineFire="
                    + offlineFire
                    + ", duplicateRejected="
                    + duplicateTriggerRejected
                    + ", removed="
                    + removedTrigger
                    + ", gone="
                    + goneTrigger
                    + ", afterFire="
                    + afterFire;
            }

            return "stages="
                + stages.descriptors().size()
                + ", compiled="
                + line.id()
                + "/"
                + line.stageCount()
                + ", triggers="
                + action.triggers().types().size()
                + ", alias="
                + alias
                + ", invalid=["
                + invalid
                + "], run=["
                + run
                + "], custom=["
                + custom
                + "], customTrigger=["
                + triggerCustom
                + "]";
        }
    }

    /**
     * script 条件表达式引擎：能力位/服务、变量与函数表、算术与逻辑求值、
     * 白名单与语法/类型/缺失/步数/长度/深度错误码、require 编译接入。
     */
    private String runScriptProbe() {
        ExpressionEngine engine = Octant.api().services().find(ExpressionEngine.class).orElse(null);
        if (engine == null) {
            return "disabled";
        }
        boolean capability = Octant.api().capabilities().has(Capability.SCRIPT);
        int variables = engine.variables().size();
        int functions = engine.functions().size();
        boolean variablesOk = engine.variables().contains("health_percent")
            && engine.variables().contains("target_tags")
            && engine.variables().contains("combo");
        boolean functionsOk = engine.functions().containsAll(
            Set.of("min", "max", "abs", "round", "floor", "ceil", "clamp", "contains")
        );
        boolean arith = engine.evaluate("1 + 2 * 3", ExpressionContext.empty()).asNumber() == 7.0D;
        ExpressionContext context = ExpressionContext.builder()
            .put("health_percent", 0.2D)
            .put("target_exists", true)
            .put("level", 3)
            .put("sneaking", true)
            .put("trigger", "right-click")
            .put("target_tags", List.of("boss", "elite"))
            .build();
        boolean logic = engine.test("health_percent < 0.3 && target_exists && (level >= 5 || sneaking)", context);
        boolean string = engine.test("trigger == 'right-click' && contains(target_tags, 'boss')", context);
        boolean funcEval = engine.evaluate("clamp(round(min(10, max(4, 7)) * 2 / 4), 0, 5)", ExpressionContext.empty()).asNumber() == 4.0D;
        CompiledExpression compiled = engine.compile(" health_percent < 0.5 ");
        boolean compiledOk = "health_percent < 0.5".equals(compiled.source()) && compiled.evaluate(context).asBoolean();

        String whitelist = this.scriptErrorCode(() -> engine.compile("probe_unknown_variable > 0"));
        String syntax = this.scriptErrorCode(() -> engine.compile("1 +"));
        String type = this.scriptErrorCode(() -> engine.evaluate("1 + true", ExpressionContext.empty()));
        String missing = "skipped";
        if (!engine.variables().isEmpty()) {
            String probeVariable = engine.variables().stream().findFirst().orElse("health");
            missing = this.scriptErrorCode(() -> engine.evaluate(probeVariable, ExpressionContext.empty()));
        }
        boolean missingOk = "skipped".equals(missing) || "SCRIPT_MISSING_VARIABLE".equals(missing);

        ExpressionLimits limits = engine.limits();
        String stepExpr = "1" + "+1".repeat(limits.maxSteps());
        String step = "skipped";
        if (stepExpr.length() <= limits.maxLength()) {
            step = this.scriptErrorCode(() -> engine.evaluate(stepExpr, ExpressionContext.empty()));
        }
        boolean stepOk = "skipped".equals(step) || "SCRIPT_STEP_LIMIT".equals(step);

        String length = this.scriptErrorCode(() -> engine.compile("1".repeat(limits.maxLength() + 1)));
        String depthExpr = "(".repeat(limits.maxDepth() + 1) + "1" + ")".repeat(limits.maxDepth() + 1);
        String depth = "skipped";
        if (depthExpr.length() <= limits.maxLength()) {
            depth = this.scriptErrorCode(() -> engine.compile(depthExpr));
        }
        boolean depthOk = "skipped".equals(depth) || "SCRIPT_DEPTH_LIMIT".equals(depth);

        ActionService action = Octant.api().services().find(ActionService.class).orElse(null);
        String requireCompile = "action-disabled";
        String requireInvalid = "action-disabled";
        String branchCompile = "action-disabled";
        String branchInvalid = "action-disabled";
        String writeInvalid = "action-disabled";
        String branchShape = "action-disabled";
        String stages = "0";
        if (action != null) {
            stages = String.valueOf(action.stages().descriptors().size());
            Map<String, Object> goodDocument = new LinkedHashMap<>();
            goodDocument.put("target", Map.of("type", "self", "allow-empty", true));
            List<Object> goodPipeline = new ArrayList<>();
            Map<String, Object> goodParams = new LinkedHashMap<>();
            goodParams.put("condition", "health_percent < 0.3");
            goodParams.put("message", "生命须低于30%");
            goodPipeline.add(Map.of("require", goodParams));
            goodPipeline.add(Map.of("message", Map.of("text", "script probe")));
            goodDocument.put("pipeline", goodPipeline);
            try {
                ActionLine line = action.compiler().compile(
                    new ActionDefinition("probe/require", "probe", "probe", goodDocument)
                );
                requireCompile = "ok/" + line.stageCount() + "/" + line.stages().get(0).type();
            } catch (ActionException failure) {
                requireCompile = "failed:"
                    + failure.diagnostics().stream().<CharSequence>map(ActionDiagnostic::format).collect(Collectors.joining(" | "));
            }

            Map<String, Object> badDocument = new LinkedHashMap<>();
            badDocument.put("target", Map.of("type", "self", "allow-empty", true));
            badDocument.put("pipeline", List.of(Map.of("require", Map.of("condition", "probe_unknown_variable > 0"))));
            try {
                action.compiler().compile(new ActionDefinition("probe/require-bad", "probe", "probe", badDocument));
                requireInvalid = "none";
            } catch (ActionException failure) {
                requireInvalid = failure.diagnostics()
                    .stream()
                    .map(diagnostic -> diagnostic.code() + "@" + diagnostic.path())
                    .collect(Collectors.joining("+"));
            }

            Map<String, Object> branchDocument = scriptDocument(
                scriptSetVar("combo", "combo + 1"),
                scriptCondition("combo >= 1",
                    List.of(scriptMessage("then")),
                    List.of(scriptMessage("else")))
            );
            try {
                ActionLine line = action.compiler().compile(
                    new ActionDefinition("probe/branch", "probe", "probe", branchDocument)
                );
                ActionStage branch = line.stages().size() > 1 ? line.stages().get(1) : null;
                if (branch == null || !"condition".equals(branch.type())) {
                    branchCompile = "unexpected/" + line.stageCount();
                } else {
                    branchCompile = "ok/" + line.stageCount() + "/" + branch.type()
                        + "/" + branch.children().size() + "/" + branch.elseChildren().size();
                }
            } catch (ActionException failure) {
                branchCompile = "failed:"
                    + failure.diagnostics().stream().<CharSequence>map(ActionDiagnostic::format).collect(Collectors.joining(" | "));
            }

            Map<String, Object> branchBadDocument = scriptDocument(
                scriptCondition("probe_unknown_variable > 0",
                    List.of(scriptMessage("then")),
                    null)
            );
            branchInvalid = scriptDiagnosticLiteral(action, "probe/branch-bad", branchBadDocument);

            Map<String, Object> writeBadDocument = scriptDocument(
                scriptSetVar("probe_unknown_variable", "1")
            );
            writeInvalid = scriptDiagnosticLiteral(action, "probe/set-var-bad", writeBadDocument);

            Map<String, Object> shapeBadDocument = scriptDocument(
                scriptMap("condition", scriptMap("condition", "combo == 1"))
            );
            branchShape = scriptDiagnosticLiteral(action, "probe/branch-shape", shapeBadDocument);
        }
        boolean requireOk = "action-disabled".equals(requireCompile) || "ok/2/require".equals(requireCompile);
        boolean requireInvalidOk = "action-disabled".equals(requireInvalid)
            || "ACT015@pipeline[0].require.condition".equals(requireInvalid);
        boolean branchOk = "action-disabled".equals(branchCompile) || "ok/4/condition/1/1".equals(branchCompile);
        boolean branchInvalidOk = "action-disabled".equals(branchInvalid)
            || "ACT015@pipeline[0].condition.condition".equals(branchInvalid);
        boolean writeInvalidOk = "action-disabled".equals(writeInvalid)
            || "ACT016@pipeline[0].set-var.name".equals(writeInvalid);
        boolean branchShapeOk = "action-disabled".equals(branchShape)
            || "ACT007@pipeline[0].condition.then".equals(branchShape);

        boolean passed = capability
            && variablesOk
            && functionsOk
            && arith
            && logic
            && string
            && funcEval
            && compiledOk
            && "SCRIPT_UNKNOWN_VARIABLE".equals(whitelist)
            && "SCRIPT_SYNTAX".equals(syntax)
            && "SCRIPT_TYPE".equals(type)
            && missingOk
            && stepOk
            && "SCRIPT_LENGTH_LIMIT".equals(length)
            && depthOk
            && requireOk
            && requireInvalidOk
            && branchOk
            && branchInvalidOk
            && writeInvalidOk
            && branchShapeOk;
        return "passed="
            + passed
            + ", capability="
            + capability
            + ", variables="
            + variables
            + ", functions="
            + functions
            + ", variablesOk="
            + variablesOk
            + ", functionsOk="
            + functionsOk
            + ", arith="
            + arith
            + ", logic="
            + logic
            + ", string="
            + string
            + ", funcEval="
            + funcEval
            + ", compiled="
            + compiledOk
            + ", whitelist="
            + whitelist
            + ", syntax="
            + syntax
            + ", type="
            + type
            + ", missing="
            + missing
            + ", stepLimit="
            + step
            + ", lengthLimit="
            + length
            + ", depthLimit="
            + depth
            + ", requireCompile="
            + requireCompile
            + ", requireInvalid="
            + requireInvalid
            + ", branchCompile="
            + branchCompile
            + ", branchInvalid="
            + branchInvalid
            + ", writeInvalid="
            + writeInvalid
            + ", branchShape="
            + branchShape
            + ", stages="
            + stages;
    }

    /** 执行 `/probe script`：始终返回基础探针；玩家执行时追加真实动作运行探针。 */
    private String runScriptCommand(CommandContext context) {
        return this.runScriptProbe() + " | " + this.runScriptBranchProbe(context);
    }

    private String scriptDiagnosticLiteral(ActionService action, String id, Map<String, Object> document) {
        try {
            action.compiler().compile(new ActionDefinition(id, "probe", "probe", document));
            return "none";
        } catch (ActionException failure) {
            return failure.diagnostics()
                .stream()
                .map(diagnostic -> diagnostic.code() + "@" + diagnostic.path())
                .collect(Collectors.joining("+"));
        }
    }

    private static Map<String, Object> scriptDocument(Object... stages) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("target", scriptMap("type", "self", "allow-empty", true));
        document.put("pipeline", new ArrayList<>(Arrays.asList(stages)));
        return document;
    }

    private static Map<String, Object> scriptMap(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            out.put((String) pairs[index], pairs[index + 1]);
        }
        return out;
    }

    private static Map<String, Object> scriptSetVar(String name, Object value) {
        return scriptMap("set-var", scriptMap("name", name, "value", value));
    }

    private static Map<String, Object> scriptCondition(String condition, List<Object> then, List<Object> otherwise) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("condition", condition);
        if (then != null) {
            params.put("then", then);
        }
        if (otherwise != null) {
            params.put("else", otherwise);
        }
        return scriptMap("condition", params);
    }

    private static Map<String, Object> scriptMessage(String text) {
        return scriptMap("message", scriptMap("text", text));
    }

    /**
     * 运行期分支/赋值/作用域探针：必须由真实玩家执行（主线程 ActionRunner），
     * 覆盖 then/else、嵌套分支、运行期 require、跨执行隔离、前置 require 预检
     * 可见性与数值/布尔/字符串写回；结果同时写入服务端日志供 verify-branch 门禁读取。
     */
    private String runScriptBranchProbe(CommandContext context) {
        if (context == null || !context.source().isPlayer() || context.source().uniqueId() == null) {
            return "run=player-only";
        }
        ActionService action = Octant.api().services().find(ActionService.class).orElse(null);
        if (action == null) {
            return "run=action-disabled";
        }
        UUID casterId = context.source().uniqueId();
        try {
            ActionLine main = action.compiler().compile(new ActionDefinition(
                "probe/branch-run", "probe", "probe", scriptDocument(
                    scriptSetVar("combo", "combo + 1"),
                    scriptCondition("combo == 1",
                        List.of(
                            scriptSetVar("combo", "combo + 1"),
                            scriptCondition("combo == 1",
                                List.of(scriptSetVar("combo", "99")),
                                List.of(scriptSetVar("combo", "combo + 1")))
                        ),
                        List.of(scriptSetVar("combo", "42"))),
                    scriptCondition("combo == 3",
                        List.of(scriptSetVar("combo", "combo * 2")),
                        List.of(scriptSetVar("combo", "99"))),
                    scriptMap("require", scriptMap("condition", "combo == 6"))
                )));
            ActionContext firstContext = new ActionContext(
                casterId, null, "", "probe", Map.of(), Map.of("combo", 0));
            ActionResult firstRun = action.runner().run(firstContext, main);
            String firstTrace = String.join(" > ", firstRun.trace());
            boolean assign = firstTrace.contains("set-var combo=1")
                && firstTrace.contains("set-var combo=6");
            boolean branch = firstTrace.contains("condition true: combo == 1")
                && firstTrace.contains("condition true: combo == 3");
            boolean branchFalse = firstTrace.contains("condition false: combo == 1");
            boolean nestedElse = firstTrace.contains("set-var combo=3")
                && !firstTrace.contains("set-var combo=99")
                && !firstTrace.contains("set-var combo=42");
            boolean requireAfterVar = firstRun.success()
                && firstTrace.contains("require ok: combo == 6");

            ActionContext secondContext = new ActionContext(
                casterId, null, "", "probe", Map.of(), Map.of("combo", 0));
            ActionResult secondRun = action.runner().run(secondContext, main);
            String secondTrace = String.join(" > ", secondRun.trace());
            boolean scope = secondRun.success() && secondTrace.equals(firstTrace);
            boolean isolated = numberEquals(firstContext.variables().get("combo"), 0.0D)
                && numberEquals(secondContext.variables().get("combo"), 0.0D);

            ActionLine guard = action.compiler().compile(new ActionDefinition(
                "probe/branch-guard", "probe", "probe", scriptDocument(
                    scriptMap("require", scriptMap("condition", "combo == 0")),
                    scriptSetVar("combo", "combo + 1"),
                    scriptMap("require", scriptMap("condition", "combo == 1"))
                )));
            ActionResult guardRun = action.runner().run(new ActionContext(
                casterId, null, "", "probe", Map.of(), Map.of("combo", 0)), guard);
            String guardTrace = String.join(" > ", guardRun.trace());
            boolean guardOk = guardRun.success()
                && guardTrace.contains("set-var combo=1")
                && guardTrace.contains("require ok: combo == 1");
            ActionResult guardBlocked = action.runner().run(new ActionContext(
                casterId, null, "", "probe", Map.of(), Map.of("combo", 5)), guard);
            String blockedTrace = String.join(" > ", guardBlocked.trace());
            boolean precheck = guardBlocked.failure() == ActionFailure.REQUIREMENT_NOT_MET
                && blockedTrace.contains("require blocked: combo == 0")
                && !blockedTrace.contains("set-var");
            requireAfterVar = requireAfterVar && guardOk;

            ActionLine types = action.compiler().compile(new ActionDefinition(
                "probe/branch-types", "probe", "probe", scriptDocument(
                    scriptSetVar("combo", "true"),
                    scriptCondition("combo",
                        List.of(scriptSetVar("combo", "'ok'")),
                        List.of(scriptSetVar("combo", "0"))),
                    scriptCondition("combo == 'ok'",
                        List.of(scriptSetVar("combo", "1")),
                        List.of(scriptSetVar("combo", "0"))),
                    scriptMap("require", scriptMap("condition", "combo == 1"))
                )));
            ActionResult typesRun = action.runner().run(new ActionContext(
                casterId, null, "", "probe", Map.of(), Map.of()), types);
            String typesTrace = String.join(" > ", typesRun.trace());
            boolean typesOk = typesRun.success()
                && typesTrace.contains("set-var combo=true")
                && typesTrace.contains("set-var combo=ok")
                && typesTrace.contains("set-var combo=1")
                && typesTrace.contains("require ok: combo == 1");

            boolean passed = assign && branch && branchFalse && nestedElse && requireAfterVar
                && scope && isolated && precheck && typesOk;
            String result = "passed=" + passed
                + ", branch=" + branch
                + ", assign=" + assign
                + ", scope=" + scope
                + ", isolated=" + isolated
                + ", branchFalse=" + branchFalse
                + ", nestedElse=" + nestedElse
                + ", requireAfterVar=" + requireAfterVar
                + ", precheck=" + precheck
                + ", types=" + typesOk
                + ", trace=" + firstTrace;
            this.getLogger().info("Script run probe: " + result);
            return "Script run probe: " + result;
        } catch (ActionException failure) {
            String detail = failure.diagnostics()
                .stream()
                .map(diagnostic -> diagnostic.code() + "@" + diagnostic.path())
                .collect(Collectors.joining("+"));
            String result = "passed=false, error=" + detail;
            this.getLogger().warning("Script run probe: " + result);
            return "Script run probe: " + result;
        } catch (RuntimeException failure) {
            String result = "passed=false, error=" + failure.getClass().getSimpleName()
                + ": " + failure.getMessage();
            this.getLogger().warning("Script run probe: " + result);
            return "Script run probe: " + result;
        }
    }

    private static boolean numberEquals(Object value, double expected) {
        return value instanceof Number number && Double.compare(number.doubleValue(), expected) == 0;
    }

    private String scriptErrorCode(Runnable action) {
        try {
            action.run();
            return "none";
        } catch (ExpressionException expected) {
            return expected.code();
        } catch (RuntimeException other) {
            return other.getClass().getSimpleName();
        }
    }

    /**
     * ui 菜单槽位、分页切片、聊天输入与非法布局拒绝。
     * 真实玩家执行时额外打开含三种图标的菜单并读回槽位 ItemMeta（模型闭环）。
     */
    private Player resolvePerfPlayer(CommandContext context) {
        if (context != null && context.source() != null
                && context.source().nativeSource() instanceof Player player && player.isOnline()) {
            return player;
        }
        for (Player online : this.getServer().getOnlinePlayers()) {
            if (online.isOnline()) {
                return online;
            }
        }
        return null;
    }

    private int parsePerfSeconds(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private String runUiProbe(CommandContext context) {
        MenuService menus = (MenuService)Octant.api().services().find(MenuService.class).orElse(null);
        ChatInputService chats = (ChatInputService)Octant.api().services().find(ChatInputService.class).orElse(null);
        if (menus == null) {
            return "disabled";
        } else {
            MenuDefinition menu = MenuBuilder.builder("probe/ui")
                .title("<gold>Octant UI Probe</gold>")
                .rows(3)
                .layout(new String[]{"#########", "# A B C #", "#########"})
                .icon('#', new MenuIcon("black_stained_glass_pane", " ", List.of(), 1, false))
                .icon('A', new MenuIcon("clock", "<yellow>UI Probe</yellow>", List.of("<gray>click=ok</gray>"), 1, true,
                    "scoria:vessel_rank_02", 1001))
                .icon('B', new MenuIcon("paper", "<green>Legacy</green>", List.of("<gray>legacy</gray>"), 1, false))
                .icon('C', new MenuIcon("stone", "<red>Fallback</red>", List.of("<gray>fallback</gray>"), 1, false,
                    "bad model", 1001))
                .onClick('A', (sessionx, click) -> {
                })
                .build();

            String invalid;
            try {
                MenuBuilder.builder("probe/bad").layout(new String[]{"###"}).build();
                invalid = "none";
            } catch (IllegalArgumentException illegalArgument3) {
                invalid = illegalArgument3.getMessage();
            }

            List<MenuEntry> entries = new ArrayList<>();

            for (int index = 1; index <= 12; index++) {
                entries.add(new MenuEntry(MenuIcon.named("paper", "第 " + index + " 条")));
            }

            MenuDefinition paged = MenuPages.place(MenuBuilder.builder("probe/pager").title("<gold>分页探针</gold>"), List.of(10, 11, 12, 13, 14), entries, 2, 5)
                .build();
            String pagination = "pages="
                + paged.page().pages()
                + ", page="
                + paged.page().page()
                + ", pageSlots="
                + paged.slots().size()
                + ", hasPrev="
                + paged.page().hasPrevious()
                + ", hasNext="
                + paged.page().hasNext();
            String opened = "console";
            if (context != null && context.source().isPlayer() && context.source().uniqueId() != null) {
                UUID playerId = context.source().uniqueId();
                MenuSession session = menus.open(playerId, menu, Map.of("probe", "true"));
                boolean present = menus.session(playerId).isPresent();
                // 连续刷新两次：验证同一非法 model 的 warning 只记一次，且模型字段不丢失。
                session.refresh();
                session.refresh();
                String modelProbe = runUiModelProbe(playerId);
                opened = "opened=true, session=" + present + ", refresh=true, leftOpen=true, " + modelProbe;
            }

            return "menu="
                + menu.id()
                + "/"
                + menu.rows()
                + "x9, slots="
                + menu.slots().size()
                + ", chatInput="
                + (chats != null)
                + ", pagination=["
                + pagination
                + "], invalid=["
                + invalid
                + "], "
                + opened;
        }
    }

    /**
     * 读取真实玩家打开菜单的顶部背包槽位：A 同时写 item_model+custom_model_data，
     * B 为旧 5 参图标，C 为非法模型回退但仍保留 custom_model_data。
     */
    private String runUiModelProbe(UUID playerId) {
        Player player = this.getServer().getPlayer(playerId);
        if (player == null) {
            return "menuModel=player-offline";
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        NamespacedKey expectedModel = new NamespacedKey("scoria", "vessel_rank_02");

        ItemStack a = top.getItem(11);
        ItemMeta aMeta = a == null ? null : a.getItemMeta();
        boolean aOk = a != null && a.getType() == Material.CLOCK && aMeta != null
            && aMeta.hasItemModel()
            && expectedModel.equals(aMeta.getItemModel())
            && aMeta.hasCustomModelData()
            && aMeta.getCustomModelData() == 1001
            && aMeta.hasDisplayName()
            && aMeta.getDisplayName() != null
            && aMeta.getDisplayName().contains("UI Probe")
            && aMeta.getLore() != null
            && aMeta.getLore().size() == 1
            && aMeta.getLore().get(0).contains("click=ok")
            && Boolean.TRUE.equals(aMeta.getEnchantmentGlintOverride());

        ItemStack b = top.getItem(13);
        ItemMeta bMeta = b == null ? null : b.getItemMeta();
        boolean bOk = b != null && b.getType() == Material.PAPER && bMeta != null
            && !bMeta.hasItemModel()
            && !bMeta.hasCustomModelData()
            && bMeta.getDisplayName() != null
            && bMeta.getDisplayName().contains("Legacy");

        ItemStack c = top.getItem(15);
        ItemMeta cMeta = c == null ? null : c.getItemMeta();
        boolean cOk = c != null && c.getType() == Material.STONE && cMeta != null
            && !cMeta.hasItemModel()
            && cMeta.hasCustomModelData()
            && cMeta.getCustomModelData() == 1001
            && cMeta.getDisplayName() != null
            && cMeta.getDisplayName().contains("Fallback");

        boolean passed = aOk && bOk && cOk;
        String readA = aMeta == null ? "null"
            : (aMeta.hasItemModel() ? aMeta.getItemModel().toString() : "none")
                + "/" + (aMeta.hasCustomModelData() ? aMeta.getCustomModelData() : "none");
        String readB = bMeta == null ? "null"
            : (bMeta.hasItemModel() ? bMeta.getItemModel().toString() : "none")
                + "/" + (bMeta.hasCustomModelData() ? bMeta.getCustomModelData() : "none");
        String readC = cMeta == null ? "null"
            : (cMeta.hasItemModel() ? cMeta.getItemModel().toString() : "none")
                + "/" + (cMeta.hasCustomModelData() ? cMeta.getCustomModelData() : "none");
        String summary = "passed=" + passed
            + ", a=" + aOk
            + ", b=" + bOk
            + ", c=" + cOk
            + ", aModel=" + readA
            + ", bModel=" + readB
            + ", cModel=" + readC
            + ", itemModel=true";
        this.getLogger().info("UI model probe: " + summary);
        return "menuModel=[" + summary + "]";
    }

    @EventHandler(
        priority = EventPriority.MONITOR
    )
    public void onServerLoad(ServerLoadEvent event) {
        this.getLogger().info("Item probe (server-load): " + this.runItemProbe());
        this.getLogger().info("Stat probe (server-load): " + this.runStatProbe());
        this.getLogger().info("Craft probe (server-load): " + this.runCraftProbe());
        this.getLogger().info("Datapack probe (server-load): " + this.runDataPackStatusProbe());
        this.getServer().getScheduler().runTask(this, () -> {
            this.getLogger().info("Datapack zip probe (runtime): " + this.runDataPackZipProbe());
            this.getLogger().info("Datapack reload probe (runtime): " + this.runDataPackReloadProbe());
            this.getLogger().info("Resource pack probe (runtime): " + this.runResourcePackProbe());
            this.getLogger().info("Assets probe: " + this.runAssetsProbe());
            this.getLogger().info("Animation probe: " + this.runAnimationProbe());
            this.getLogger().info("Datapack probe (runtime status): " + this.runDataPackStatusProbe());
        });
    }

    /**
     * item 源解析、PDC 标记、发放回执与厂商样本可用性。
     */
    private String runItemProbe() {
        ItemService items = (ItemService)Octant.api().services().find(ItemService.class).orElse(null);
        if (items == null) {
            return "disabled";
        } else {
            ItemRef mmo = ItemRef.parse("mmoitems:SWORD:LONG_SWORD");
            ItemStack probe = new ItemStack(Material.PAPER);
            ItemMeta meta = probe.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer().set(new NamespacedKey("probe", "item_id"), PersistentDataType.STRING, "probe:ruby");
                probe.setItemMeta(meta);
            }

            String pdc = items.identify(probe).<String>map(ItemRef::key).orElse("<empty>");
            String resolveMmo = items.resolve(mmo.key()).<String>map(ItemRef::key).orElse("<empty>");
            String createMmo = items.create(mmo).map(stackx -> stackx.getType() + "x" + stackx.getAmount()).orElse("<empty>");
            String identifyMmo = items.create(mmo).flatMap(items::identify).<String>map(ItemRef::key).orElse("<empty>");
            String createVanilla = items.create(ItemRef.parse("minecraft:stone", 3)).map(stackx -> stackx.getType() + "x" + stackx.getAmount()).orElse("<empty>");
            GiveResult offlineReceipt = items.giveResult(
                UUID.nameUUIDFromBytes("octant-item-probe".getBytes(StandardCharsets.UTF_8)), ItemRef.parse("minecraft:stone", 2)
            );
            GiveResult partialReceipt = GiveResult.of(ItemRef.parse("minecraft:stone", 2), 1, 1);
            GiveResult deliveredReceipt = GiveResult.delivered(ItemRef.parse("minecraft:stone", 2));
            Map<String, String> sampleRefs = new LinkedHashMap<>();
            sampleRefs.put("neigeitems:ExampleItem", "neige");
            sampleRefs.put("nexo:forest_axe", "nexo");
            sampleRefs.put("oraxen:example_sword", "oraxen");
            sampleRefs.put("craftengine:default:cap", "craftengine");
            if (this.pluginEnabled("ItemsAdder")) {
                String iaSample = this.ensureItemsAdderSample();
                if (iaSample != null) {
                    sampleRefs.put(iaSample, "itemsadder");
                }
            }

            String rpgSample = this.ensureRpgItemsSample();
            if (rpgSample != null) {
                sampleRefs.put(rpgSample, "rpgitems");
            }

            String sxSample = this.ensureSxItemSample();
            if (sxSample != null) {
                sampleRefs.put(sxSample, "sxitem");
            }

            List<String> samples = new ArrayList<>();
            int d1Passed = 0;
            int d1Expected = 0;
            if (this.pluginEnabled("ItemsAdder")) {
                d1Expected++;
            }

            if (this.pluginEnabled("RPGItems")) {
                d1Expected++;
            }

            if (this.pluginEnabled("SX-Item")) {
                d1Expected++;
            }

            boolean samplesOk = true;

            for (Entry<String, String> entry : sampleRefs.entrySet()) {
                String key = entry.getKey();
                Optional<ItemStack> stack = items.create(ItemRef.parse(key));
                String created = stack.<String>map(item -> item.getType() + "x" + item.getAmount()).orElse("<empty>");
                String identified = stack.flatMap(items::identify).<String>map(ItemRef::key).orElse("<empty>");
                String sample = key + "=" + created + "/" + identified;
                samples.add(sample);
                if (isD1Kind(entry.getValue())) {
                    if (!"<empty>".equals(created) && !"<empty>".equals(identified)) {
                        d1Passed++;
                    } else {
                        samplesOk = false;
                    }
                }
            }

            samplesOk = samplesOk && d1Passed == d1Expected;
            boolean receiptOk = !offlineReceipt.success()
                && offlineReceipt.delivered() == 0
                && offlineReceipt.dropped() == 0
                && offlineReceipt.missing() == 2
                && partialReceipt.success()
                && partialReceipt.missing() == 0
                && partialReceipt.dropped() == 1
                && deliveredReceipt.success()
                && deliveredReceipt.missing() == 0;
            return "sources="
                + items.sources()
                + ", ref="
                + mmo.key()
                + ", resolve="
                + resolveMmo
                + ", pdc="
                + pdc
                + ", createMmo="
                + createMmo
                + ", identifyMmo="
                + identifyMmo
                + ", createVanilla="
                + createVanilla
                + ", receiptOk="
                + receiptOk
                + ", offlineReceipt="
                + offlineReceipt.success()
                + ":"
                + offlineReceipt.delivered()
                + "/"
                + offlineReceipt.dropped()
                + ", partialReceipt="
                + partialReceipt.delivered()
                + "/"
                + partialReceipt.dropped()
                + ", samples=["
                + String.join(", ", samples)
                + "], samplesOk="
                + samplesOk
                + ", samplesD1="
                + d1Passed
                + "/"
                + d1Expected
                + ", display="
                + items.displayName(mmo);
        }
    }

    private static boolean isD1Kind(String kind) {
        return "itemsadder".equals(kind) || "rpgitems".equals(kind) || "sxitem".equals(kind);
    }

    private boolean pluginEnabled(String name) {
        Plugin plugin = this.getServer().getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
    }

    private String ensureItemsAdderSample() {
        Plugin plugin = this.getServer().getPluginManager().getPlugin("ItemsAdder");
        if (plugin != null && plugin.isEnabled()) {
            try {
                ClassLoader loader = plugin.getClass().getClassLoader();
                Class<?> customStack = Class.forName("dev.lone.itemsadder.api.CustomStack", true, loader);

                try {
                    if (customStack.getMethod("getNamespacedIdsInRegistry").invoke(null) instanceof Collection<?> collection && !collection.isEmpty()) {
                        String id = String.valueOf(collection.iterator().next());
                        this.getLogger().info("ItemsAdder sample probe: registry=" + collection.size() + ", id=" + id);
                        return "itemsadder:" + id;
                    }

                    this.getLogger().warning("ItemsAdder sample probe: registry is empty");
                } catch (RuntimeException | ReflectiveOperationException runtimeException2) {
                    Throwable cause = (Throwable)(runtimeException2 instanceof InvocationTargetException ? runtimeException2.getCause() : runtimeException2);
                    this.getLogger().warning("ItemsAdder registry unavailable, trying built-in ids: " + cause);
                }

                for (String id : List.of("_iainternal:icon_search", "_iainternal:icon_cancel", "_iainternal:icon_left_blue")) {
                    try {
                        Object stack = customStack.getMethod("getInstance", String.class).invoke(null, id);
                        if (stack != null) {
                            this.getLogger().info("ItemsAdder sample probe: builtin id=" + id);
                            return "itemsadder:" + id;
                        }
                    } catch (RuntimeException | ReflectiveOperationException runtimeException3) {
                    }
                }

                this.getLogger().warning("ItemsAdder sample probe: no built-in id available");
                return null;
            } catch (RuntimeException | ReflectiveOperationException runtimeException4) {
                Throwable cause = (Throwable)(runtimeException4 instanceof InvocationTargetException ? runtimeException4.getCause() : runtimeException4);
                this.getLogger().warning("ItemsAdder sample unavailable: " + cause);
                return null;
            }
        } else {
            return null;
        }
    }

    private String ensureRpgItemsSample() {
        Plugin plugin = this.getServer().getPluginManager().getPlugin("RPGItems");
        if (plugin != null && plugin.isEnabled()) {
            try {
                ClassLoader loader = plugin.getClass().getClassLoader();
                Class<?> manager = Class.forName("think.rpgitems.item.ItemManager", true, loader);
                if (manager.getMethod("itemNames").invoke(null) instanceof Collection<?> collection && !collection.isEmpty()) {
                    return "rpgitems:" + collection.iterator().next();
                }

                Object item = null;

                try {
                    item = manager.getMethod("newItem", String.class, CommandSender.class).invoke(null, "OctantProbe", this.getServer().getConsoleSender());
                } catch (RuntimeException | ReflectiveOperationException runtimeException5) {
                    Throwable cause = (Throwable)(runtimeException5 instanceof InvocationTargetException ? runtimeException5.getCause() : runtimeException5);
                    this.getLogger().warning("RPGItems newItem failed: " + cause);
                }

                if (item == null) {
                    if (manager.getMethod("getItem", String.class).invoke(null, "OctantProbe") instanceof Optional<?> optional && optional.isPresent()) {
                        return "rpgitems:OctantProbe";
                    }

                    return null;
                } else {
                    String name = String.valueOf(item.getClass().getMethod("getName").invoke(item));
                    return name.isBlank() ? null : "rpgitems:" + name;
                }
            } catch (RuntimeException | ReflectiveOperationException runtimeException6) {
                Throwable cause = (Throwable)(runtimeException6 instanceof InvocationTargetException ? runtimeException6.getCause() : runtimeException6);
                this.getLogger().warning("RPGItems sample unavailable: " + cause);
                return null;
            }
        } else {
            return null;
        }
    }

    private String ensureSxItemSample() {
        Plugin plugin = this.getServer().getPluginManager().getPlugin("SX-Item");
        if (plugin != null && plugin.isEnabled()) {
            try {
                ClassLoader loader = plugin.getClass().getClassLoader();
                Class<?> api = Class.forName("github.saukiya.sxitem.SXItem", true, loader);
                Object manager = api.getMethod("getItemManager").invoke(null);
                if (manager == null) {
                    return null;
                } else if (Boolean.TRUE.equals(manager.getClass().getMethod("hasItem", String.class).invoke(manager, "OctantProbe"))) {
                    return "sxitem:OctantProbe";
                } else {
                    Path file = plugin.getDataFolder().toPath().resolve("Item").resolve("OctantProbe.yml");
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, "OctantProbe:\n  Name: \"&bOctant Probe\"\n  ID: STONE\n", StandardCharsets.UTF_8);
                    manager.getClass().getMethod("loadItem", String.class, File.class).invoke(manager, "OctantProbe", file.toFile());
                    return "sxitem:OctantProbe";
                }
            } catch (IOException | RuntimeException | ReflectiveOperationException iOException) {
                Throwable cause = (Throwable)(iOException instanceof InvocationTargetException ? iOException.getCause() : iOException);
                this.getLogger().warning("SX-Item sample unavailable: " + cause);
                return null;
            }
        } else {
            return null;
        }
    }

    /**
     * 原生属性只读绑定、apply 门禁与离线拒绝。
     */
    private String runAttributeProbe() {
        AttributeService attributes = (AttributeService)Octant.api().services().find(AttributeService.class).orElse(null);
        if (attributes == null) {
            return "Attribute probe: passed=false, attribute=disabled";
        } else {
            boolean capability = Octant.api().capabilities().has(Capability.ATTRIBUTE);
            boolean applyAllowed = Octant.api().platform().supports(PlatformCapability.ATTRIBUTE_APPLY);
            AttributeHandle maxHealth = (AttributeHandle)attributes.find("max_health").orElse(null);
            AttributeHandle movement = (AttributeHandle)attributes.find("minecraft:movement_speed").orElse(null);
            boolean found = maxHealth != null && movement != null;
            UUID offline = UUID.nameUUIDFromBytes("octant-attribute-offline".getBytes(StandardCharsets.UTF_8));
            NamespacedKey source = new NamespacedKey("octant", "probe_attribute");
            String offlineReason = "-";

            try {
                if (maxHealth != null) {
                    maxHealth.base(offline);
                    offlineReason = "no-error";
                }
            } catch (AttributeException attributeException) {
                offlineReason = attributeException.reason().name();
            }

            boolean offlineOk = "PLAYER_OFFLINE".equals(offlineReason);
            String offlineApplyReason = "-";

            try {
                if (maxHealth != null) {
                    maxHealth.apply(offline, source, 1.0);
                    offlineApplyReason = "no-error";
                }
            } catch (AttributeException attributeException2) {
                offlineApplyReason = attributeException2.reason().name();
            }

            boolean offlineApplyOk = maxHealth != null
                && (applyAllowed ? "PLAYER_OFFLINE".equals(offlineApplyReason) : "ATTRIBUTE_APPLY_DISABLED".equals(offlineApplyReason));
            String onlineResult = "none";
            boolean onlineOk = true;
            boolean rereadClean = false;
            Collection<? extends Player> onlinePlayers = this.getServer().getOnlinePlayers();
            if (!onlinePlayers.isEmpty() && maxHealth != null) {
                Player player = onlinePlayers.iterator().next();
                NamespacedKey foreignSource = new NamespacedKey("octant", "probe_foreign");
                AttributeInstance instance = player.getAttribute(Attribute.MAX_HEALTH);
                if (instance == null) {
                    onlineResult = "error=ATTRIBUTE_UNAVAILABLE";
                    onlineOk = false;
                } else {
                    double before = instance.getValue();

                    try {
                        maxHealth.apply(player.getUniqueId(), source, 1.0);
                        double appliedValue = instance.getValue();
                        boolean appliedClean = maxHealth.foreignModifiers(player.getUniqueId()).stream().noneMatch(source::equals);
                        AttributeHandle reread = (AttributeHandle)attributes.find("max_health").orElse(null);
                        rereadClean = reread != null && reread.foreignModifiers(player.getUniqueId()).stream().noneMatch(source::equals);
                        boolean appliedOk = close(appliedValue, before + 1.0);
                        maxHealth.apply(player.getUniqueId(), source, 2.0);
                        double replacedValue = instance.getValue();
                        boolean replacedClean = maxHealth.foreignModifiers(player.getUniqueId()).stream().noneMatch(source::equals);
                        boolean replacedOk = close(replacedValue, before + 2.0);
                        instance.addModifier(new AttributeModifier(foreignSource, 1.0, Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
                        boolean foreignSeen = maxHealth.foreignModifiers(player.getUniqueId()).stream().anyMatch(foreignSource::equals);
                        double foreignValue = instance.getValue();
                        boolean foreignValueOk = close(foreignValue, before + 3.0);

                        for (AttributeModifier modifier : List.copyOf(instance.getModifiers())) {
                            if (foreignSource.equals(modifier.getKey())) {
                                instance.removeModifier(modifier);
                            }
                        }

                        boolean foreignCleaned = maxHealth.foreignModifiers(player.getUniqueId()).stream().noneMatch(foreignSource::equals);
                        maxHealth.remove(player.getUniqueId(), source);
                        double removedValue = instance.getValue();
                        boolean removedClean = maxHealth.foreignModifiers(player.getUniqueId()).stream().noneMatch(source::equals);
                        boolean removedOk = close(removedValue, before);
                        onlineOk = appliedClean
                            && appliedOk
                            && rereadClean
                            && replacedClean
                            && replacedOk
                            && foreignSeen
                            && foreignValueOk
                            && foreignCleaned
                            && removedClean
                            && removedOk;
                        onlineResult = "base="
                            + before
                            + ", applied="
                            + appliedClean
                            + "@"
                            + appliedValue
                            + ", replaced="
                            + replacedClean
                            + "@"
                            + replacedValue
                            + ", foreign="
                            + foreignSeen
                            + "/"
                            + foreignCleaned
                            + "@"
                            + foreignValue
                            + ", removed="
                            + removedClean
                            + "@"
                            + removedValue
                            + ", ok="
                            + onlineOk;
                    } catch (AttributeException attributeException3) {
                        onlineResult = "error=" + attributeException3.reason();
                        onlineOk = false;
                    } finally {
                        try {
                            maxHealth.remove(player.getUniqueId(), source);
                        } catch (AttributeException ignored) {
                        }

                        for (AttributeModifier modifier : List.copyOf(instance.getModifiers())) {
                            if (foreignSource.equals(modifier.getKey())) {
                                instance.removeModifier(modifier);
                            }
                        }
                    }
                }
            }

            if (!onlinePlayers.isEmpty() && maxHealth != null) {
                this.getLogger().info("Attribute reread: clean=" + rereadClean);
            }

            boolean passed = capability && found && offlineOk && offlineApplyOk && onlineOk;
            return "Attribute probe: passed="
                + passed
                + ", capability="
                + capability
                + ", applyAllowed="
                + applyAllowed
                + ", maxHealth="
                + (maxHealth == null ? "missing" : maxHealth.key())
                + ", movementSpeed="
                + (movement == null ? "missing" : movement.key())
                + ", offline="
                + offlineReason
                + ", applyOffline="
                + offlineApplyReason
                + ", online="
                + onlineResult;
        }
    }

    private static boolean close(double left, double right) {
        return Math.abs(left - right) <= 1.0E-4;
    }

    /**
     * stat 固定值/百分比加算、幂等、上下限与持久化重载。
     */
    private String runStatProbe() {
        StatService stats = (StatService)Octant.api().services().find(StatService.class).orElse(null);
        if (stats == null) {
            return "disabled";
        } else {
            StatKey key = StatKey.parse("octant:attack-power");
            stats.registerKey(StatDefinition.of(key, 10.0, 0.0, 100.0));
            UUID playerId = UUID.nameUUIDFromBytes("octant-stat-probe".getBytes(StandardCharsets.UTF_8));
            stats.invalidate(playerId);
            StatContainer container = stats.container(playerId);
            container.setBase(key, 10.0);
            container.addModifier(StatModifier.flat(key, 5.0, "probe:flat"));
            container.addModifier(StatModifier.percent(key, 0.2, "probe:percent-a"));
            container.addModifier(StatModifier.percent(key, 0.1, "probe:percent-b"));
            double total = container.get(key);
            container.addModifier(StatModifier.flat(key, 5.0, "probe:flat"));
            double stable = container.get(key);
            boolean idempotent = Math.abs(total - stable) < 1.0E-6;
            int removed = container.removeModifiers("probe:flat");
            int removedAgain = container.removeModifiers("probe:flat");
            double afterRemove = container.get(key);
            container.setBase(key, 25.0);
            double afterBase = container.get(key);
            container.addModifier(StatModifier.percent(key, 10.0, "probe:cap"));
            double capped = container.get(key);
            container.removeModifiers("probe:cap");
            long revisionBeforeOverwrite = container.revision();
            stats.registerKey(StatDefinition.of(key, 10.0, 0.0, 20.0));
            double overwritten = container.get(key);
            boolean overwriteDirty = container.revision() > revisionBeforeOverwrite && container.changedKeys().contains(key);
            boolean overwrite = Math.abs(overwritten - 20.0) < 1.0E-6;
            stats.registerKey(StatDefinition.of(key, 10.0, 0.0, 100.0));
            StatKey negative = StatKey.parse("octant:negative");
            stats.registerKey(StatDefinition.of(negative, 0.0, -100.0, 80.0));
            container.setBase(negative, 0.0);
            container.addModifier(StatModifier.flat(negative, -2.0, "probe:negative"));
            double negativeFlat = container.get(negative);
            boolean negativeInRange = negativeFlat < 0.0;
            container.addModifier(StatModifier.percent(negative, 0.1, "probe:negative"));
            double negativePercent = container.get(negative);
            boolean negativeCalculation = Math.abs(negativePercent - -2.2) < 1.0E-6;
            container.removeModifiers("probe:negative");
            double negativeReset = container.get(negative);
            long revisionBeforeDirty = container.revision();
            container.addModifier(StatModifier.flat(negative, -1.0, "probe:dirty"));
            boolean dirtySignal = container.revision() > revisionBeforeDirty && container.changedKeys().contains(negative);
            container.clearChangedKeys();
            boolean dirtyCleared = container.changedKeys().isEmpty();
            container.removeModifiers("probe:dirty");
            final StatKey contributedKey = StatKey.parse("octant:contributed");
            stats.registerKey(StatDefinition.of(contributedKey, 0.0, 0.0, 100.0));
            final double[] contributorFlat = new double[]{5.0};
            final double[] contributorPercent = new double[]{0.1};
            StatContributor contributor = new StatContributor() {
                public String source() {
                    return "probe:contributor";
                }

                public void contribute(UUID player, StatContributionSink sink) {
                    sink.flat(contributedKey, contributorFlat[0]);
                    sink.percent(contributedKey, contributorPercent[0]);
                }
            };
            stats.registerContributor(contributor);
            container.setBase(contributedKey, 10.0);
            double contributed = container.get(contributedKey);
            boolean contributorApplied = Math.abs(contributed - 16.5) < 1.0E-6;
            contributorFlat[0] = 6.0;
            contributorPercent[0] = 0.0;
            stats.registerContributor(contributor);
            double contributorReplaced = container.get(contributedKey);
            boolean contributorReplace = Math.abs(contributorReplaced - 16.0) < 1.0E-6;
            long revisionBeforeContribution = container.revision();
            contributorFlat[0] = 7.0;
            contributorPercent[0] = 0.1;
            stats.refreshContributors(playerId);
            double contributorRefreshed = container.get(contributedKey);
            boolean contributorRefresh = Math.abs(contributorRefreshed - 18.7) < 1.0E-6
                && container.revision() > revisionBeforeContribution
                && container.changedKeys().contains(contributedKey);
            stats.unregisterContributor("probe:contributor");
            double contributorAfterRemove = container.get(contributedKey);
            boolean contributorRemoved = Math.abs(contributorAfterRemove - 10.0) < 1.0E-6;
            StatKey revocable = StatKey.parse("octant:revocable");
            stats.registerKey(StatDefinition.of(revocable, 10.0, 0.0, 100.0));
            container.setBase(revocable, 20.0);
            container.addModifier(StatModifier.flat(revocable, 5.0, "probe:revocable"));
            double revocableBefore = container.get(revocable);
            Optional<StatDefinition> removedDefinition = stats.unregisterKey(revocable);
            double revokedValue = container.get(revocable);
            boolean keyUnregistered = removedDefinition.isPresent()
                && stats.definition(revocable).isEmpty()
                && !stats.keys().contains(revocable)
                && !container.keys().contains(revocable)
                && container.modifiers(revocable).isEmpty()
                && Math.abs(revokedValue) < 1.0E-6;
            stats.registerKey(StatDefinition.of(revocable, 10.0, 0.0, 100.0));
            double reRegistered = container.get(revocable);
            boolean keyReRegistered = Math.abs(reRegistered - 10.0) < 1.0E-6;
            double persistedBase = container.base(key);
            stats.flush();
            stats.invalidate(playerId);
            double reloaded = stats.container(playerId).base(key);
            boolean passed = idempotent
                && removed == 1
                && removedAgain == 0
                && overwrite
                && overwriteDirty
                && negativeInRange
                && negativeCalculation
                && Math.abs(negativeReset) < 1.0E-6
                && dirtySignal
                && dirtyCleared
                && contributorApplied
                && contributorReplace
                && contributorRefresh
                && contributorRemoved
                && keyUnregistered
                && keyReRegistered;
            return "passed="
                + passed
                + ", key="
                + key.key()
                + ", total="
                + total
                + ", stable="
                + stable
                + ", idempotent="
                + idempotent
                + ", removed="
                + removed
                + ", removedAgain="
                + removedAgain
                + ", afterRemove="
                + afterRemove
                + ", afterBase="
                + afterBase
                + ", capped="
                + capped
                + ", overwrite="
                + overwrite
                + ", overwriteDirty="
                + overwriteDirty
                + ", negativeFlat="
                + negativeFlat
                + ", negativePercent="
                + negativePercent
                + ", negativeReset="
                + negativeReset
                + ", dirtySignal="
                + dirtySignal
                + ", dirtyCleared="
                + dirtyCleared
                + ", contributorApplied="
                + contributorApplied
                + ", contributorReplace="
                + contributorReplace
                + ", contributorRefresh="
                + contributorRefresh
                + ", contributorRemoved="
                + contributorRemoved
                + ", contributed="
                + contributed
                + ", contributorReplaced="
                + contributorReplaced
                + ", contributorRefreshed="
                + contributorRefreshed
                + ", contributorAfterRemove="
                + contributorAfterRemove
                + ", keyUnregistered="
                + keyUnregistered
                + ", keyReRegistered="
                + keyReRegistered
                + ", revokedBefore="
                + revocableBefore
                + ", revokedValue="
                + revokedValue
                + ", reRegistered="
                + reRegistered
                + ", persisted="
                + persistedBase
                + ", reloaded="
                + reloaded
                + ", keys="
                + stats.keys().size();
        }
    }

    /**
     * 统一经济门面的后端探测、扣款与入账回执。
     */
    private String runEconomyProbe(boolean write) {
        EconomyService economy = (EconomyService)Octant.api().services().find(EconomyService.class).orElse(null);
        if (economy == null) {
            return "passed=false, reason=service-missing";
        } else {
            UUID probe = UUID.fromString("00000000-0000-0000-0000-0000000000ec");
            StringBuilder text = new StringBuilder();
            text.append("available=").append(economy.available());
            text.append(", active=").append(economy.activeId()).append(':').append(economy.activeName());
            text.append(", currency=").append(economy.defaultCurrency());
            text.append(", fractions=").append(economy.fractionalDigits());
            text.append(", format=").append(economy.format(1.5));
            text.append(", providers=[");
            boolean first = true;

            for (EconomyProvider provider : economy.providers()) {
                if (!first) {
                    text.append(' ');
                }

                first = false;
                text.append(provider.id()).append(':').append(provider.name()).append('=').append(provider.available() ? "up" : "down");
            }

            text.append(']');
            if (!economy.available()) {
                return "passed=false, " + text + ", reason=no-provider";
            } else {
                String currency = economy.defaultCurrency();
                double before = economy.balance(probe, currency);
                text.append(", balance=").append(economy.format(currency, before));
                if (!write) {
                    text.append(", write=skipped");
                    return "passed=true, " + text;
                } else {
                    EconomyTransaction deposit = economy.deposit(probe, currency, 5.0, "probe:deposit");
                    EconomyTransaction withdraw = economy.withdraw(probe, currency, 5.0, "probe:withdraw");
                    double after = economy.balance(probe, currency);
                    boolean passed = deposit.success() && withdraw.success() && Math.abs(after - before) < 1.0E-4;
                    text.append(", deposit=")
                        .append(deposit.success())
                        .append(", withdraw=")
                        .append(withdraw.success())
                        .append(", after=")
                        .append(economy.format(currency, after))
                        .append(", error=")
                        .append(deposit.error() != null ? deposit.error() : (withdraw.error() != null ? withdraw.error() : "-"));
                    return "passed=" + passed + ", " + text;
                }
            }
        }
    }

    /**
     * 配方册加载、一次性报价、解锁、会话推进与失败原因。
     */
    private String runCraftProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            UUID playerId = UUID.nameUUIDFromBytes("octant-craft-probe".getBytes(StandardCharsets.UTF_8));
            Recipe quick = Recipe.builder("octant:probe_elixir", "probe:alchemy")
                .ingredient(ItemRef.parse("minecraft:stone", 2))
                .result(ItemRef.parse("minecraft:diamond", 1))
                .durationTicks(0L)
                .fee(12.5)
                .experience(7)
                .quality("normal", 0.7)
                .quality("rare", 0.3)
                .build();
            Recipe slow = Recipe.builder("octant:probe_slow", "probe:alchemy")
                .ingredient(ItemRef.parse("minecraft:stone", 1))
                .result(ItemRef.parse("minecraft:diamond", 2))
                .durationTicks(200L)
                .quality("normal", 0.7)
                .quality("rare", 0.3)
                .build();
            Recipe unlucky = Recipe.builder("octant:probe_unlucky", "probe:alchemy")
                .result(ItemRef.parse("minecraft:stone", 1))
                .durationTicks(0L)
                .successChance(0.0)
                .build();
            Recipe locked = Recipe.builder("octant:probe_locked", "probe:alchemy").permission("octant.probe.hidden").build();
            List.of(quick, slow, unlucky, locked).forEach(crafts.recipes()::register);
            Octant.api().services().register(QualityRoll.class, (QualityRoll)(weights, randomValue) -> "rare");
            int all = crafts.recipes().all().size();
            int visible = crafts.recipes().visible(playerId).size();
            String missing = this.expectCraft(Reason.RECIPE_NOT_FOUND, () -> crafts.quote(playerId, "octant:missing"));
            String hidden = this.expectCraft(Reason.RECIPE_LOCKED, () -> crafts.quote(playerId, locked.id()));
            CraftQuote completedQuote = crafts.quote(playerId, quick.id());
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal completedJournal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false);
            CraftSession completed = crafts.start(completedQuote, completedJournal);
            String replay = this.expectCraft(
                Reason.QUOTE_UNKNOWN, () -> crafts.start(completedQuote, new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false))
            );
            CraftQuote runningQuote = crafts.quote(playerId, slow.id());
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal runningJournal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false);
            CraftSession running = crafts.start(runningQuote, runningJournal);
            CraftQuote blockedQuote = crafts.quote(playerId, slow.id());
            String busy = this.expectCraft(Reason.BUSY, () -> crafts.start(blockedQuote, new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false)));
            CraftSession cancelled = crafts.cancel(running.id());
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal commitJournal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, true);
            CraftSession commitFailure = crafts.start(crafts.quote(playerId, quick.id()), commitJournal);
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal chanceJournal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false);
            CraftSession chanceFailure = crafts.start(crafts.quote(playerId, unlucky.id()), chanceJournal);
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal beginJournal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(true, false);
            String beginFailure = this.expectCraft(Reason.TRANSACTION_FAILED, () -> crafts.start(crafts.quote(playerId, quick.id()), beginJournal));
            boolean passed = completed.state() == CraftSessionState.COMPLETED
                && "rare".equals(completed.quality())
                && completedJournal.begins == 1
                && completedJournal.commits == 1
                && replay.equals(Reason.QUOTE_UNKNOWN.name())
                && busy.equals(Reason.BUSY.name())
                && cancelled.state() == CraftSessionState.CANCELLED
                && runningJournal.rollbacks == 1
                && commitFailure.state() == CraftSessionState.FAILED
                && commitJournal.compensations == 1
                && chanceFailure.state() == CraftSessionState.FAILED
                && chanceJournal.rollbacks == 1
                && beginFailure.equals(Reason.TRANSACTION_FAILED.name())
                && beginJournal.compensations == 1
                && crafts.active(playerId, "probe:alchemy").isEmpty();
            return "passed="
                + passed
                + ", recipes="
                + all
                + ", visible="
                + visible
                + ", missing="
                + missing
                + ", locked="
                + hidden
                + ", fee="
                + completedQuote.fee()
                + ", completed="
                + completed.state()
                + ", quality="
                + completed.quality()
                + ", journal="
                + completedJournal.begins
                + "/"
                + completedJournal.commits
                + ", replay="
                + replay
                + ", busy="
                + busy
                + ", cancelled="
                + cancelled.state()
                + ", rollback="
                + runningJournal.rollbacks
                + ", commitFailure="
                + commitFailure.state()
                + ", compensate="
                + commitJournal.compensations
                + ", chanceFailure="
                + chanceFailure.state()
                + ", chanceRollback="
                + chanceJournal.rollbacks
                + ", beginFailure="
                + beginFailure
                + ", beginCompensate="
                + beginJournal.compensations;
        }
    }

    private String expectCraft(Reason expected, Runnable action) {
        try {
            action.run();
            return "NONE";
        } catch (CraftException craftException) {
            return craftException.reason() == expected ? craftException.reason().name() : "UNEXPECTED_" + craftException.reason().name();
        }
    }

    /**
     * 真实玩家背包：扣料、发产物、经验结算与提交失败回滚。
     */
    private String runCraftRealProbe(Player player) {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            Recipe success = Recipe.builder("octant:real_success", "probe:real")
                .ingredient(ItemRef.parse("minecraft:stone", 1))
                .result(ItemRef.parse("minecraft:diamond", 1))
                .durationTicks(0L)
                .experience(5)
                .quality("rare", 1.0)
                .successChance(1.0)
                .build();
            Recipe rollback = Recipe.builder("octant:real_rollback", "probe:real")
                .ingredient(ItemRef.parse("minecraft:stone", 1))
                .result(ItemRef.parse("minecraft:octant_missing_result", 1))
                .durationTicks(0L)
                .quality("rare", 1.0)
                .successChance(1.0)
                .build();
            Recipe fee = Recipe.builder("octant:real_fee", "probe:real")
                .ingredient(ItemRef.parse("minecraft:stone", 1))
                .result(ItemRef.parse("minecraft:diamond", 1))
                .durationTicks(0L)
                .quality("rare", 1.0)
                .fee(3.0)
                .successChance(1.0)
                .build();
            Recipe full = Recipe.builder("octant:real_full", "probe:real")
                .ingredient(ItemRef.parse("minecraft:stone", 1))
                .result(ItemRef.parse("minecraft:diamond", 1))
                .durationTicks(0L)
                .quality("rare", 1.0)
                .successChance(1.0)
                .build();
            List.of(success, rollback, fee, full).forEach(crafts.recipes()::register);
            ItemStack[] original = snapshotPlayerInventory(player);
            int originalTotalExperience = player.getTotalExperience();
            int originalLevel = player.getLevel();
            float originalExp = player.getExp();
            List<UUID> dropBaseline = nearbyDropIds(player);
            String missingReason = "NONE";
            boolean missingRollback = false;
            boolean successOk = false;
            boolean rollbackOk = false;
            String feeReason = "NONE";
            boolean feeUntouched = false;
            String fullReceipt = "NONE";
            boolean fullOk = false;
            String successError = "NONE";
            String rollbackError = "NONE";
            String fatalError = "NONE";
            String successInventory = "NONE";
            String successState = "NONE";
            String successFailure = "NONE";
            int successStone = -1;
            int successDiamond = -1;
            int successExp = -1;

            try {
                resetPlayer(player);

                try {
                    crafts.start(crafts.quote(player.getUniqueId(), success.id()));
                } catch (RuntimeException runtimeException7) {
                    missingReason = runtimeException7 instanceof CraftException craft ? craft.reason().name() : runtimeException7.getClass().getSimpleName();
                }

                missingRollback = missingReason.equals(Reason.TRANSACTION_FAILED.name())
                    && countMaterial(player, Material.STONE) == 0
                    && countMaterial(player, Material.DIAMOND) == 0
                    && player.getTotalExperience() == 0;
                resetPlayer(player);
                player.getInventory().setItem(0, new ItemStack(Material.STONE, 1));
                resetExperience(player);
                ItemService itemService = (ItemService)Octant.api().services().find(ItemService.class).orElse(null);
                int beforeStone = countMaterial(player, Material.STONE);
                String slotZero = player.getInventory().getItem(0) == null ? "null" : player.getInventory().getItem(0).getType().name();
                String identified = itemService == null
                    ? "no-item-service"
                    : itemService.identify(player.getInventory().getItem(0)).<String>map(ItemRef::key).orElse("none");
                successInventory = "stone=" + beforeStone + ",slot0=" + slotZero + ",identify=" + identified;

                try {
                    CraftSession successSession = crafts.start(crafts.quote(player.getUniqueId(), success.id()));
                    successState = successSession.state().name();
                    successFailure = successSession.failure();
                    successExp = player.getTotalExperience();
                    successStone = countMaterial(player, Material.STONE);
                    successDiamond = countMaterial(player, Material.DIAMOND);
                    successOk = successSession.state() == CraftSessionState.COMPLETED && successStone == 0 && successDiamond == 1 && successExp == 5;
                } catch (RuntimeException runtimeException8) {
                    successError = runtimeException8.getClass().getSimpleName() + ": " + runtimeException8.getMessage();
                }

                resetPlayer(player);
                player.getInventory().setItem(0, new ItemStack(Material.STONE, 1));
                resetExperience(player);

                try {
                    CraftSession rollbackSession = crafts.start(crafts.quote(player.getUniqueId(), rollback.id()));
                    rollbackOk = rollbackSession.state() == CraftSessionState.FAILED
                        && countMaterial(player, Material.STONE) == 1
                        && countMaterial(player, Material.DIAMOND) == 0
                        && player.getTotalExperience() == 0;
                } catch (RuntimeException runtimeException9) {
                    rollbackError = runtimeException9.getClass().getSimpleName() + ": " + runtimeException9.getMessage();
                }

                resetPlayer(player);
                player.getInventory().setItem(0, new ItemStack(Material.STONE, 1));
                resetExperience(player);

                try {
                    crafts.start(crafts.quote(player.getUniqueId(), fee.id()));
                } catch (RuntimeException runtimeException10) {
                    feeReason = runtimeException10 instanceof CraftException craft ? craft.reason().name() : runtimeException10.getClass().getSimpleName();
                }

                feeUntouched = feeReason.equals(Reason.TRANSACTION_FAILED.name())
                    && countMaterial(player, Material.STONE) == 1
                    && countMaterial(player, Material.DIAMOND) == 0
                    && player.getTotalExperience() == 0;
                resetPlayer(player);

                for (int slot = 0; slot < 36; slot++) {
                    player.getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
                }

                resetExperience(player);
                CraftSession fullSession = crafts.start(crafts.quote(player.getUniqueId(), full.id()));
                int fullInInventory = countMaterial(player, Material.DIAMOND);
                int fullDropped = countNewDrops(player, dropBaseline, Material.DIAMOND);
                fullReceipt = fullSession.state().name() + "/inventory=" + fullInInventory + "/dropped=" + fullDropped;
                fullOk = fullSession.state() == CraftSessionState.COMPLETED && fullInInventory == 0 && fullDropped == 1;
            } catch (RuntimeException runtimeException11) {
                fatalError = runtimeException11.getClass().getSimpleName() + ": " + runtimeException11.getMessage();
            } finally {
                restorePlayer(player, original, originalTotalExperience, originalLevel, originalExp);
                removeNewDrops(player, dropBaseline);
                crafts.recipes().unregister(success.id());
                crafts.recipes().unregister(rollback.id());
                crafts.recipes().unregister(fee.id());
                crafts.recipes().unregister(full.id());
            }

            boolean passed = fatalError.equals("NONE") && missingRollback && successOk && rollbackOk && feeUntouched && fullOk;
            return "passed="
                + passed
                + ", player="
                + player.getName()
                + ", missing="
                + missingReason
                + "/"
                + missingRollback
                + ", success="
                + successOk
                + "/exp="
                + successExp
                + ", successState="
                + successState
                + ", successFailure="
                + successFailure
                + ", successStone="
                + successStone
                + ",successDiamond="
                + successDiamond
                + ", successInventory="
                + successInventory
                + ", successError="
                + successError
                + ", commitFailure="
                + rollbackOk
                + ", rollbackError="
                + rollbackError
                + ", fee="
                + feeReason
                + "/untouched="
                + feeUntouched
                + ", full="
                + fullReceipt
                + "/ok="
                + fullOk
                + ", fatal="
                + fatalError;
        }
    }

    private static ItemStack[] snapshotPlayerInventory(Player player) {
        ItemStack[] source = player.getInventory().getContents();
        ItemStack[] copy = new ItemStack[source.length];

        for (int index = 0; index < source.length; index++) {
            copy[index] = source[index] == null ? null : source[index].clone();
        }

        return copy;
    }

    private static int countMaterial(Player player, Material material) {
        int count = 0;

        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && stack.getType() == material) {
                count += stack.getAmount();
            }
        }

        return count;
    }

    private static List<UUID> nearbyDropIds(Player player) {
        List<UUID> ids = new ArrayList<>();

        for (Entity entity : player.getWorld().getNearbyEntities(player.getLocation(), 3.0, 3.0, 3.0)) {
            if (entity instanceof Item) {
                ids.add(entity.getUniqueId());
            }
        }

        return ids;
    }

    private static int countNewDrops(Player player, List<UUID> before, Material material) {
        int count = 0;

        for (Entity entity : player.getWorld().getNearbyEntities(player.getLocation(), 3.0, 3.0, 3.0)) {
            if (entity instanceof Item) {
                Item item = (Item)entity;
                if (!before.contains(entity.getUniqueId()) && item.getItemStack().getType() == material) {
                    count += item.getItemStack().getAmount();
                }
            }
        }

        return count;
    }

    private static void removeNewDrops(Player player, List<UUID> before) {
        for (Entity entity : player.getWorld().getNearbyEntities(player.getLocation(), 3.0, 3.0, 3.0)) {
            if (entity instanceof Item && !before.contains(entity.getUniqueId())) {
                entity.remove();
            }
        }
    }

    private static void resetPlayer(Player player) {
        player.getInventory().clear();
        resetExperience(player);
    }

    private static void resetExperience(Player player) {
        player.setTotalExperience(0);
        player.setLevel(0);
        player.setExp(0.0F);
    }

    private static void restorePlayer(Player player, ItemStack[] inventory, int totalExperience, int level, float exp) {
        ItemStack[] copy = new ItemStack[inventory.length];

        for (int index = 0; index < inventory.length; index++) {
            copy[index] = inventory[index] == null ? null : inventory[index].clone();
        }

        player.getInventory().setContents(copy);
        player.setTotalExperience(totalExperience);
        player.setLevel(level);
        player.setExp(exp);
    }

    /**
     * 配置目录配方加载与问题计数。
     */
    private String runCraftConfigProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            Plugin octant = this.getServer().getPluginManager().getPlugin("Octant");
            if (octant == null) {
                return "octant-missing";
            } else {
                Path directory = octant.getDataFolder().toPath().resolve("recipes");
                Path file = directory.resolve("__probe.yml");
                boolean apiRecipeKept = crafts.recipes().find("octant:probe_elixir").isPresent();

                try {
                    Files.createDirectories(directory);
                    Files.writeString(
                        file,
                        "schema-version: 1\nmodule: craft\nnamespace: probe\nrecipes:\n  config_pill:\n    station: probe:bench\n    duration: 2s\n    ingredients:\n      - item: minecraft:glass_bottle\n        amount: 2\n    results:\n      - minecraft:glass_bottle\n    required-level: 3\n    fee: 1.5\n    success-chance: 0.75\n    experience: 4\n    quality:\n      normal: 0.6\n      rare: 0.4\n  broken:\n    duration: 2s\n    ingredients: []\n",
                        StandardCharsets.UTF_8
                    );
                    RecipeLoadReport loaded = crafts.reloadRecipes();
                    boolean found = crafts.recipes().find("probe:config_pill").isPresent();
                    boolean rejected = crafts.recipes().find("probe:broken").isEmpty();
                    boolean parsed = crafts.recipes()
                        .find("probe:config_pill")
                        .map(
                            recipe -> recipe.durationTicks() == 40L
                                    && recipe.requiredLevel() == 3
                                    && recipe.qualityWeights().size() == 2
                                    && Math.abs(recipe.fee() - 1.5) < 1.0E-9
                        )
                        .orElse(false);
                    Files.deleteIfExists(file);
                    RecipeLoadReport cleaned = crafts.reloadRecipes();
                    boolean removed = crafts.recipes().find("probe:config_pill").isEmpty();
                    boolean apiKeptAfter = crafts.recipes().find("octant:probe_elixir").isPresent();
                    boolean passed = loaded.loaded() >= 1
                        && loaded.failed() == 1
                        && found
                        && rejected
                        && parsed
                        && cleaned.removed() >= 1
                        && removed
                        && apiRecipeKept
                        && apiKeptAfter;
                    return "passed="
                        + passed
                        + ", loaded="
                        + loaded.loaded()
                        + ", failed="
                        + loaded.failed()
                        + ", found="
                        + found
                        + ", rejected="
                        + rejected
                        + ", parsed="
                        + parsed
                        + ", removed="
                        + cleaned.removed()
                        + ", cleaned="
                        + removed
                        + ", apiKept="
                        + apiKeptAfter
                        + ", problems="
                        + loaded.problems().size();
                } catch (IOException iOException2) {
                    return "passed=false, io=" + iOException2.getMessage();
                }
            }
        }
    }

    /**
     * 会话 Started / Finished 事件各触发次数。
     */
    private String runCraftEventsProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            UUID playerId = UUID.nameUUIDFromBytes("octant-craft-events".getBytes(StandardCharsets.UTF_8));
            Recipe ok = Recipe.builder("octant:probe_event_ok", "probe:event_station")
                .result(ItemRef.parse("minecraft:diamond", 1))
                .durationTicks(0L)
                .successChance(1.0)
                .quality("rare", 1.0)
                .build();
            Recipe unlucky = Recipe.builder("octant:probe_event_fail", "probe:event_station")
                .result(ItemRef.parse("minecraft:stone", 1))
                .durationTicks(0L)
                .successChance(0.0)
                .build();
            Recipe slow = Recipe.builder("octant:probe_event_slow", "probe:event_station")
                .result(ItemRef.parse("minecraft:stone", 1))
                .durationTicks(40L)
                .successChance(1.0)
                .build();
            List.of(ok, unlucky, slow).forEach(crafts.recipes()::register);
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeCraftListener listener = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeCraftListener();
            this.getServer().getPluginManager().registerEvents(listener, this);

            String failure;
            try {
                CraftSession completed = crafts.start(crafts.quote(playerId, ok.id()), new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false));
                CraftSession failed = crafts.start(crafts.quote(playerId, unlucky.id()), new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false));
                CraftSession running = crafts.start(crafts.quote(playerId, slow.id()), new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false));
                CraftSession cancelled = crafts.cancel(running.id());
                boolean states = completed.state() == CraftSessionState.COMPLETED
                    && failed.state() == CraftSessionState.FAILED
                    && cancelled.state() == CraftSessionState.CANCELLED;
                int total = listener.events.size();
                int started = listener.started.size();
                boolean size = total == 3 && started == 3;
                boolean order = size
                    && listener.started.get(0).session().id().equals(completed.id())
                    && listener.events.get(0).session().id().equals(completed.id())
                    && listener.started.get(1).session().id().equals(failed.id())
                    && listener.events.get(1).session().id().equals(failed.id())
                    && listener.started.get(2).session().id().equals(cancelled.id())
                    && listener.events.get(2).session().id().equals(cancelled.id());
                boolean payload = order
                    && listener.events.get(0).successful()
                    && listener.events.get(0).recipeId().equals(ok.id())
                    && listener.events.get(0).playerId().equals(playerId)
                    && !listener.events.get(0).quality().isEmpty()
                    && listener.events.get(1).failure().startsWith("success chance")
                    && !listener.events.get(2).successful()
                    && listener.events.get(2).failure().isEmpty()
                    && listener.started.get(0).durationTicks() == 0L
                    && listener.started.get(1).playerId().equals(playerId)
                    && listener.started.get(2).durationTicks() == 40L
                    && listener.started.get(2).station().equals("probe:event_station");
                boolean passed = states && size && order && payload;
                failure = "passed="
                    + passed
                    + ", events="
                    + total
                    + ", started="
                    + started
                    + ", completed="
                    + completed.state()
                    + ", failed="
                    + failed.state()
                    + ", cancelled="
                    + cancelled.state()
                    + ", quality="
                    + (size ? listener.events.get(0).quality() : "-")
                    + ", failure=["
                    + (size ? listener.events.get(1).failure() : "-")
                    + "]";
            } finally {
                HandlerList.unregisterAll(listener);
            }

            return failure;
        }
    }

    /**
     * 工位占用、按工位查询与菜单数据面。
     */
    private String runCraftStationProbe() {
        CraftStationService stations = (CraftStationService)Octant.api().services().find(CraftStationService.class).orElse(null);
        if (stations == null) {
            return "disabled";
        } else if (this.getServer().getWorlds().isEmpty()) {
            return "passed=false, reason=no-world";
        } else {
            World world = (World)this.getServer().getWorlds().get(0);
            Block block = world.getBlockAt(0, 100, 0);
            Material original = block.getType();
            boolean registered = false;

            String failure;
            try {
                stations.register("probe:bench", Material.BREWING_STAND);
                registered = true;
                block.setType(Material.BREWING_STAND, false);
                boolean found = stations.stationAt(block).filter("probe:bench"::equals).isPresent();
                boolean listed = stations.stations().contains("probe:bench");
                stations.unregister("probe:bench");
                registered = false;
                boolean removed = stations.stationAt(block).isEmpty();
                boolean passed = found && listed && removed;
                failure = "passed="
                    + passed
                    + ", found="
                    + found
                    + ", listed="
                    + listed
                    + ", removed="
                    + removed
                    + ", world="
                    + world.getName()
                    + ", block="
                    + block.getType();
            } finally {
                if (registered) {
                    stations.unregister("probe:bench");
                }

                block.setType(original, false);
            }

            return failure;
        }
    }

    /**
     * 1000 条临时配方的报价耗时。
     */
    private String runCraftPerfProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            UUID playerId = UUID.nameUUIDFromBytes("octant-craft-perf".getBytes(StandardCharsets.UTF_8));
            int count = 1000;
            int before = crafts.recipes().all().size();
            List<String> ids = new ArrayList<>(count);

            for (int index = 0; index < count; index++) {
                String id = "probe:perf_" + index;
                crafts.recipes().register(Recipe.builder(id, "probe:perf").result(ItemRef.parse("minecraft:stone", 1)).durationTicks(0L).build());
                ids.add(id);
            }

            int registered = crafts.recipes().all().size();
            long quoteStart = System.nanoTime();
            int quoted = 0;

            for (String id : ids) {
                crafts.quote(playerId, id);
                quoted++;
            }

            long quoteNanos = System.nanoTime() - quoteStart;
            long visibleStart = System.nanoTime();
            int visible = crafts.recipes().visible(playerId).size();
            long visibleNanos = System.nanoTime() - visibleStart;
            int removed = 0;

            for (String id : ids) {
                if (crafts.recipes().unregister(id)) {
                    removed++;
                }
            }

            int after = crafts.recipes().all().size();
            long averageMicros = quoted == 0 ? 0L : quoteNanos / (long)quoted / 1000L;
            boolean passed = quoted == count && averageMicros < 5000L && visible >= count && removed == count && after == before;
            return "passed="
                + passed
                + ", recipes="
                + count
                + ", registered="
                + registered
                + ", quoted="
                + quoted
                + ", avg-us="
                + averageMicros
                + ", visible="
                + visible
                + ", visible-us="
                + visibleNanos / 1000L
                + ", removed="
                + removed
                + ", before="
                + before
                + ", after="
                + after;
        }
    }

    /**
     * 工位被破坏后取消会话并回滚。
     */
    private String runCraftBreakProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            String stationId = "probe:break";
            String recipeId = "probe:break_slow";
            UUID playerId = UUID.nameUUIDFromBytes("octant-craft-break".getBytes(StandardCharsets.UTF_8));
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal journal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false);
            int before = crafts.recipes().all().size();
            crafts.recipes().register(Recipe.builder(recipeId, stationId).result(ItemRef.parse("minecraft:stone", 1)).durationTicks(40L).build());
            CraftSession session = null;

            String failure;
            try {
                CraftQuote quote = crafts.quote(playerId, recipeId);
                session = crafts.start(quote, journal);
                boolean running = session.state() == CraftSessionState.RUNNING;
                int cancelled = crafts.cancelAtStation(stationId);
                boolean cancelledState = session.state() == CraftSessionState.CANCELLED;
                boolean rolledBack = journal.rollbacks == 1;
                boolean cleared = crafts.active(playerId, stationId).isEmpty();
                crafts.recipes().unregister(recipeId);
                int after = crafts.recipes().all().size();
                boolean restored = after == before;
                boolean passed = running && cancelled == 1 && cancelledState && rolledBack && cleared && restored;
                failure = "passed="
                    + passed
                    + ", running="
                    + running
                    + ", cancelled="
                    + cancelled
                    + ", state="
                    + session.state()
                    + ", rollbacks="
                    + journal.rollbacks
                    + ", active="
                    + !cleared
                    + ", before="
                    + before
                    + ", after="
                    + after;
            } finally {
                crafts.recipes().unregister(recipeId);
                if (session != null && session.state() == CraftSessionState.RUNNING) {
                    crafts.cancel(session.id());
                }
            }

            return failure;
        }
    }

    /**
     * 品质档位到产物的映射。
     */
    private String runCraftQualityProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            ServiceRegistry services = Octant.api().services();
            QualityRoll original = (QualityRoll)services.find(QualityRoll.class).orElse(null);
            String stationId = "probe:quality";
            String goodId = "probe:quality_gem";
            String badId = "probe:quality_bad";
            String baseKey = "custom:probe:gem";
            String refinedKey = "custom:probe:gem_refined";
            UUID playerId = UUID.nameUUIDFromBytes("octant-craft-quality".getBytes(StandardCharsets.UTF_8));
            crafts.recipes()
                .register(
                    Recipe.builder(goodId, stationId)
                        .result(ItemRef.parse(baseKey, 1))
                        .quality("refined", 1.0)
                        .qualityResult("refined", List.of(ItemRef.parse(refinedKey, 2)))
                        .durationTicks(0L)
                        .build()
                );
            crafts.recipes().register(Recipe.builder(badId, stationId).result(ItemRef.parse(baseKey, 1)).quality("refined", 1.0).durationTicks(0L).build());
            CraftSession good = null;
            CraftSession bad = null;

            String failure;
            try {
                services.register(QualityRoll.class, (QualityRoll)(weights, randomValue) -> firstPositive(weights));
                CraftQuote quote = crafts.quote(playerId, goodId);
                cc.wecraft.octant.probe.alpha.AlphaPlugin.QualityProbeJournal journal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.QualityProbeJournal(quote);
                good = crafts.start(quote, journal);
                List<ItemRef> refined = quote.resultsFor("refined");
                List<ItemRef> fallback = quote.resultsFor("common");
                List<ItemRef> written = journal.results;
                services.register(QualityRoll.class, (QualityRoll)(weights, randomValue) -> "unknown");
                CraftQuote badQuote = crafts.quote(playerId, badId);
                cc.wecraft.octant.probe.alpha.AlphaPlugin.QualityProbeJournal badJournal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.QualityProbeJournal(
                    badQuote
                );
                bad = crafts.start(badQuote, badJournal);
                boolean passed = good.state() == CraftSessionState.COMPLETED
                    && "refined".equals(good.quality())
                    && "refined".equals(journal.quality)
                    && journal.commits == 1
                    && journal.commitsWithoutQuality == 0
                    && written.size() == 1
                    && refinedKey.equals(written.get(0).key())
                    && written.get(0).amount() == 2
                    && refined.size() == 1
                    && refined.get(0).amount() == 2
                    && fallback.size() == 1
                    && baseKey.equals(fallback.get(0).key())
                    && fallback.get(0).amount() == 1
                    && bad.state() == CraftSessionState.FAILED
                    && bad.failure().startsWith("quality roll returned unknown quality")
                    && badJournal.commits == 0
                    && badJournal.rollbacks == 1;
                failure = "passed="
                    + passed
                    + ", quality="
                    + good.quality()
                    + ", committed="
                    + journal.quality
                    + ", commits="
                    + journal.commits
                    + ", without-quality="
                    + journal.commitsWithoutQuality
                    + ", results="
                    + describeItems(written)
                    + ", fallback="
                    + describeItems(fallback)
                    + ", state="
                    + good.state()
                    + ", unknown="
                    + bad.state()
                    + ", unknown-rollbacks="
                    + badJournal.rollbacks
                    + ", failure="
                    + bad.failure();
            } finally {
                services.unregister(QualityRoll.class);
                if (original != null) {
                    services.register(QualityRoll.class, original);
                }

                crafts.recipes().unregister(goodId);
                crafts.recipes().unregister(badId);
                if (good != null && good.state() == CraftSessionState.RUNNING) {
                    crafts.cancel(good.id());
                }

                if (bad != null && bad.state() == CraftSessionState.RUNNING) {
                    crafts.cancel(bad.id());
                }
            }

            return failure;
        }
    }

    /**
     * 工位菜单分页、点击与占用刷新。
     */
    private String runCraftMenuProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            String stationId = "probe:menu";
            String otherStation = "probe:menu_other";
            String firstId = "probe:menu_a";
            String secondId = "probe:menu_b";
            String outsideId = "probe:menu_c";
            UUID playerId = UUID.nameUUIDFromBytes("octant-craft-menu".getBytes(StandardCharsets.UTF_8));
            crafts.recipes().register(Recipe.builder(firstId, stationId).result(ItemRef.parse("minecraft:stone", 1)).durationTicks(40L).build());
            crafts.recipes().register(Recipe.builder(secondId, stationId).result(ItemRef.parse("minecraft:dirt", 1)).durationTicks(40L).build());
            crafts.recipes().register(Recipe.builder(outsideId, otherStation).result(ItemRef.parse("minecraft:stone", 1)).durationTicks(40L).build());
            cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal journal = new cc.wecraft.octant.probe.alpha.AlphaPlugin.ProbeJournal(false, false);
            CraftSession session = null;

            String failure;
            try {
                List<Recipe> here = crafts.recipes().byStation(stationId);
                List<Recipe> elsewhere = crafts.recipes().byStation(otherStation);
                List<Recipe> missing = crafts.recipes().byStation(" probe:missing ");
                List<Recipe> visible = crafts.recipes().visibleByStation(playerId, stationId);
                List<Recipe> blank = crafts.recipes().visibleByStation(playerId, "  ");
                MenuBuilder menu = MenuBuilder.builder("probe:station_menu").title("工位配方").rows(1);
                List<String> ids = new ArrayList<>();

                for (Recipe recipe : here) {
                    int slot = ids.size();
                    menu.slot(slot, MenuIcon.named("stone", recipe.id()), (ignored, click) -> {
                    });
                    ids.add(recipe.id());
                }

                MenuDefinition definition = menu.build();
                CraftQuote quote = crafts.quote(playerId, firstId);
                session = crafts.start(quote, journal);
                List<CraftSession> occupied = crafts.activeAtStation(stationId);
                List<CraftSession> otherOccupied = crafts.activeAtStation(otherStation);
                boolean occupiedMatched = occupied.size() == 1 && occupied.get(0).id().equals(session.id());
                crafts.cancel(session.id());
                List<CraftSession> released = crafts.activeAtStation(stationId);
                boolean passed = here.size() == 2
                    && elsewhere.size() == 1
                    && missing.isEmpty()
                    && visible.size() == 2
                    && blank.isEmpty()
                    && definition.rows() == 1
                    && definition.slots().size() == 2
                    && ids.equals(List.of(firstId, secondId))
                    && occupiedMatched
                    && otherOccupied.isEmpty()
                    && released.isEmpty();
                failure = "passed="
                    + passed
                    + ", station-recipes="
                    + here.size()
                    + ", other="
                    + elsewhere.size()
                    + ", missing="
                    + missing.size()
                    + ", visible="
                    + visible.size()
                    + ", blank="
                    + blank.size()
                    + ", menu-slots="
                    + definition.slots().size()
                    + ", menu-rows="
                    + definition.rows()
                    + ", ids="
                    + ids
                    + ", active="
                    + occupied.size()
                    + ", other-active="
                    + otherOccupied.size()
                    + ", released="
                    + released.size()
                    + ", state="
                    + session.state();
            } finally {
                crafts.recipes().unregister(firstId);
                crafts.recipes().unregister(secondId);
                crafts.recipes().unregister(outsideId);
                if (session != null && session.state() == CraftSessionState.RUNNING) {
                    crafts.cancel(session.id());
                }
            }

            return failure;
        }
    }

    /**
     * 多文件同名配方的覆盖顺序。
     */
    private String runCraftOverrideProbe() {
        CraftService crafts = (CraftService)Octant.api().services().find(CraftService.class).orElse(null);
        if (crafts == null) {
            return "disabled";
        } else {
            String recipeId = "override_target";
            String stationId = "probe:override";
            Path directory = this.getDataFolder().toPath().getParent().resolve("Octant").resolve("recipes");
            Path earlier = directory.resolve("probe-zz-a.yml");
            Path later = directory.resolve("probe-zz-b.yml");
            int before = crafts.recipes().all().size();
            boolean created = false;

            try {
                try {
                    Files.createDirectories(directory);
                    Files.writeString(earlier, overrideRecipeYaml(stationId, "minecraft:stone"));
                    Files.writeString(later, overrideRecipeYaml(stationId, "minecraft:dirt"));
                    created = true;
                } catch (IOException iOException3) {
                    return "passed=false, reason=io: " + iOException3.getMessage();
                }

                RecipeLoadReport report = crafts.reloadRecipes();
                Optional<Recipe> resolved = crafts.recipes().find(recipeId);
                boolean laterWins = resolved.<String>map(recipe -> ((ItemRef)recipe.results().get(0)).key()).filter("minecraft:dirt"::equals).isPresent();
                boolean diagnosed = report.problems().stream().anyMatch(problem -> problem.contains("probe-zz-b.yml") && problem.contains("重复配方 ID"));
                String diagnosis = report.problems().stream().filter(problem -> problem.contains(recipeId)).findFirst().orElse("-");
                return "passed="
                    + (laterWins && diagnosed)
                    + ", loaded="
                    + report.loaded()
                    + ", problems="
                    + report.problems().size()
                    + ", resolved="
                    + resolved.<String>map(recipe -> ((ItemRef)recipe.results().get(0)).key()).orElse("-")
                    + ", diagnosis=["
                    + diagnosis
                    + "]";
            } finally {
                if (created) {
                    try {
                        Files.deleteIfExists(earlier);
                        Files.deleteIfExists(later);
                    } catch (IOException iOException4) {
                        this.getLogger().warning("Craft override probe cleanup failed: " + iOException4.getMessage());
                    }

                    RecipeLoadReport restored = crafts.reloadRecipes();
                    boolean clean = restored.loaded() >= 4 && crafts.recipes().find(recipeId).isEmpty() && crafts.recipes().all().size() == before;
                    String restoreLine = "restore=" + clean + ", loaded=" + restored.loaded() + ", total=" + crafts.recipes().all().size() + ", before=" + before;
                    if (clean) {
                        this.getLogger().info("Craft override probe " + restoreLine);
                    } else {
                        this.getLogger().warning("Craft override probe cleanup incomplete: " + restoreLine);
                    }
                }
            }
        }
    }

    /**
     * 重启后离线 journal 快照的保留与孤儿标记。
     */
    private String runCraftOrphanProbe() {
        Path journalDirectory = this.getDataFolder().toPath().getParent().resolve("Octant").resolve("craft").resolve("journal");
        Path flag = this.getDataFolder().toPath().resolve("probe-orphan.flag");
        if (!Files.isRegularFile(flag)) {
            return "skipped";
        } else {
            UUID quoteId;
            try {
                quoteId = UUID.fromString(Files.readString(flag).trim());
            } catch (IllegalArgumentException | IOException illegalArgument4) {
                return "passed=false, reason=flag: " + illegalArgument4.getMessage();
            }

            Path snapshot = journalDirectory.resolve(quoteId + ".yml");
            Path orphan = journalDirectory.resolve(quoteId + ".yml.orphan");
            boolean preserved = Files.isRegularFile(snapshot);
            boolean renamed = Files.isRegularFile(orphan);
            boolean cleaned = false;

            try {
                Files.deleteIfExists(snapshot);
                Files.deleteIfExists(orphan);
                Files.deleteIfExists(flag);
                cleaned = true;
            } catch (IOException iOException5) {
                this.getLogger().warning("Craft orphan probe cleanup failed: " + iOException5.getMessage());
            }

            return "passed=" + (preserved && !renamed) + ", quote=" + quoteId + ", preserved=" + preserved + ", orphan=" + renamed + ", cleaned=" + cleaned;
        }
    }

    private String runCraftOrphanSeed() {
        Path journalDirectory = this.getDataFolder().toPath().getParent().resolve("Octant").resolve("craft").resolve("journal");
        Path flag = this.getDataFolder().toPath().resolve("probe-orphan.flag");
        UUID quoteId = UUID.nameUUIDFromBytes("octant-orphan-quote".getBytes(StandardCharsets.UTF_8));
        UUID playerId = UUID.nameUUIDFromBytes("octant-orphan-player".getBytes(StandardCharsets.UTF_8));

        try {
            Files.createDirectories(journalDirectory);
            Files.createDirectories(flag.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("quote", quoteId.toString());
            yaml.set("player", playerId.toString());
            yaml.set("recipe", "probe:orphan");
            yaml.set("station", "probe:orphan");
            yaml.set("created-at", System.currentTimeMillis());
            yaml.set("inventory-size", 41);
            yaml.set("experience.total", 0);
            yaml.set("experience.level", 0);
            yaml.set("experience.progress", 0.0);
            ItemStack stack = new ItemStack(Material.STONE, 3);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("slot", 0);
            entry.put("item", stack.serialize());
            List<Map<String, Object>> items = new ArrayList<>();
            items.add(entry);
            yaml.set("items", items);
            yaml.save(journalDirectory.resolve(quoteId + ".yml").toFile());
            Files.writeString(flag, quoteId.toString(), StandardCharsets.UTF_8);
            return "seeded=true, quote=" + quoteId + ", player=" + playerId + ", path=" + journalDirectory;
        } catch (RuntimeException | IOException runtimeException12) {
            return "seeded=false, reason=" + runtimeException12.getMessage();
        }
    }

    private String runCraftLoginSeed(Player player) {
        Path journalDirectory = this.getDataFolder().toPath().getParent().resolve("Octant").resolve("craft").resolve("journal");
        Path flag = this.getDataFolder().toPath().resolve("probe-login.flag");
        UUID quoteId = UUID.nameUUIDFromBytes("octant-login-quote".getBytes(StandardCharsets.UTF_8));

        try {
            Files.createDirectories(journalDirectory);
            Files.createDirectories(flag.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("quote", quoteId.toString());
            yaml.set("player", player.getUniqueId().toString());
            yaml.set("recipe", "probe:login");
            yaml.set("station", "probe:login");
            yaml.set("created-at", System.currentTimeMillis());
            yaml.set("inventory-size", player.getInventory().getContents().length);
            yaml.set("experience.total", 10);
            yaml.set("experience.level", 1);
            yaml.set("experience.progress", 0.0);
            ItemStack stack = new ItemStack(Material.STONE, 3);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("slot", 0);
            entry.put("item", stack.serialize());
            List<Map<String, Object>> items = new ArrayList<>();
            items.add(entry);
            yaml.set("items", items);
            yaml.save(journalDirectory.resolve(quoteId + ".yml").toFile());
            Files.writeString(flag, quoteId.toString(), StandardCharsets.UTF_8);
            return "seeded=true, quote=" + quoteId + ", player=" + player.getUniqueId();
        } catch (RuntimeException | IOException runtimeException13) {
            return "seeded=false, reason=" + runtimeException13.getMessage();
        }
    }

    private String runCraftLoginCheck(Player player) {
        Path journalDirectory = this.getDataFolder().toPath().getParent().resolve("Octant").resolve("craft").resolve("journal");
        Path flag = this.getDataFolder().toPath().resolve("probe-login.flag");

        UUID quoteId;
        try {
            quoteId = UUID.fromString(Files.readString(flag).trim());
        } catch (IllegalArgumentException | IOException illegalArgument5) {
            return "passed=false, reason=flag: " + illegalArgument5.getMessage();
        }

        Path snapshot = journalDirectory.resolve(quoteId + ".yml");
        boolean restored = !Files.isRegularFile(snapshot);
        boolean inventoryOk = countMaterial(player, Material.STONE) == 3
            && player.getInventory().getItem(0) != null
            && player.getInventory().getItem(0).getType() == Material.STONE;
        boolean experienceOk = player.getTotalExperience() == 10;
        boolean cleaned = false;

        try {
            Files.deleteIfExists(flag);
            cleaned = true;
        } catch (IOException iOException6) {
            this.getLogger().warning("Craft login probe cleanup failed: " + iOException6.getMessage());
        }

        return "passed="
            + (restored && inventoryOk && experienceOk)
            + ", snapshotDeleted="
            + restored
            + ", inventory="
            + inventoryOk
            + "/stone="
            + countMaterial(player, Material.STONE)
            + ", experience="
            + experienceOk
            + "/total="
            + player.getTotalExperience()
            + ", cleaned="
            + cleaned;
    }

    private static String overrideRecipeYaml(String station, String result) {
        return "schema-version: 1\nmodule: craft\nrecipes:\n  override_target:\n    station: "
            + station
            + "\n    ingredients:\n      - minecraft:stone\n    results:\n      - "
            + result
            + "\n    duration: 1t\n";
    }

    private static String firstPositive(Map<String, Double> weights) {
        for (Entry<String, Double> entry : weights.entrySet()) {
            Double weight = entry.getValue();
            if (weight != null && weight > 0.0) {
                return entry.getKey();
            }
        }

        throw new IllegalStateException("no positive quality weight");
    }

    private static String describeItems(List<ItemRef> items) {
        StringBuilder text = new StringBuilder("[");

        for (ItemRef item : items) {
            if (text.length() > 1) {
                text.append(", ");
            }

            text.append(item.key()).append(" x").append(item.amount());
        }

        return text.append(']').toString();
    }

    /**
     * 数据包生成、暂存与静态安装闭环。
     */
    private String runDataPackProbe() {
        DataPackService service = (DataPackService)Octant.api().services().find(DataPackService.class).orElse(null);
        if (service == null) {
            return "disabled";
        } else {
            DataPack pack = DataPackBuilder.named("probe_datapack")
                .namespace("probe")
                .packFormat(48)
                .supportedFormats(48, 121)
                .description("Octant datapack probe")
                .function("init", fn -> fn.line("say Octant datapack probe loaded"))
                .functionTag(FunctionTag.LOAD, new String[]{"probe:init"})
                .build();
            ValidationReport report = service.validator().validate(pack);
            DataPackHandle handle = service.install(pack);
            DataPackApplyResult result = service.apply(handle);
            return "validation="
                + report.valid()
                + "/errors="
                + report.errors().size()
                + "/warnings="
                + report.warnings().size()
                + ", status="
                + result.status()
                + ", staged="
                + handle.stagedPath()
                + ", installed="
                + handle.installedPath()
                + ", message=["
                + result.message()
                + "]";
        }
    }

    /**
     * classpath 来源的数据包安装。
     */
    private String runDataPackClasspathProbe() {
        DataPackService service = (DataPackService)Octant.api().services().find(DataPackService.class).orElse(null);
        if (service == null) {
            return "disabled";
        } else {
            DataPackHandle handle = service.install(DataPackSources.classpath("classpath_probe", this.getClass().getClassLoader(), "datapacks/classpath_probe"));
            DataPackApplyResult result = service.apply(handle);
            return "status="
                + result.status()
                + ", staged="
                + handle.stagedPath()
                + ", installed="
                + handle.installedPath()
                + ", message=["
                + result.message()
                + "]";
        }
    }

    /**
     * ZIP 来源的安装、应用与加载。
     */
    private String runDataPackZipProbe() {
        DataPackService service = (DataPackService)Octant.api().services().find(DataPackService.class).orElse(null);
        if (service == null) {
            return "disabled";
        } else {
            DataPack pack = DataPackBuilder.named("probe_zip")
                .namespace("probe")
                .packFormat(48)
                .supportedFormats(48, 121)
                .description("Octant datapack ZIP probe")
                .function("init", fn -> fn.line("say Octant zip datapack loaded"))
                .functionTag(FunctionTag.LOAD, new String[]{"probe:init"})
                .build();
            Path root = null;

            String archive;
            try {
                root = Files.createTempDirectory("octant-zip-probe-");
                Path source = root.resolve("probe_zip");
                pack.writeTo(source);
                Path archivex = root.resolve("probe_zip.zip");
                zipDirectory(source, archivex, "probe_zip");
                DataPackHandle handle = service.install(DataPackSources.zip("probe_zip", archivex));
                DataPackApplyResult result = service.apply(handle);
                return "status="
                    + result.status()
                    + ", enabled="
                    + handle.enabled()
                    + ", installed="
                    + handle.installedPath()
                    + ", message=["
                    + result.message()
                    + "]";
            } catch (IOException iOException7) {
                archive = "error=" + iOException7.getMessage();
            } finally {
                deleteTree(root);
            }

            return archive;
        }
    }

    private static void zipDirectory(Path sourceRoot, Path archive, String prefix) throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.walk(sourceRoot)) {
            files = stream.filter(x$0 -> Files.isRegularFile(x$0)).sorted().toList();
        }

        try (
            OutputStream output = Files.newOutputStream(archive);
            ZipOutputStream zip = new ZipOutputStream(output);
        ) {
            for (Path file : files) {
                String relative = sourceRoot.relativize(file).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(prefix + "/" + relative));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }

    private static void deleteTree(Path root) {
        if (root != null && Files.exists(root)) {
            try (Stream<Path> stream = Files.walk(root)) {
                stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException iOException8) {
                    }
                });
            } catch (IOException iOException9) {
            }
        }
    }

    /**
     * opt-in reload 的运行时刷新。
     */
    private String runDataPackReloadProbe() {
        DataPackService service = (DataPackService)Octant.api().services().find(DataPackService.class).orElse(null);
        if (service == null) {
            return "disabled";
        } else {
            DataPack pack = DataPackBuilder.named("probe_reload")
                .namespace("probe")
                .packFormat(48)
                .supportedFormats(48, 121)
                .description("Octant datapack runtime reload probe")
                .function("reload", fn -> fn.line("say Octant datapack runtime reloaded"))
                .functionTag(FunctionTag.LOAD, new String[]{"probe:reload"})
                .build();
            ValidationReport report = service.validator().validate(pack);
            DataPackHandle handle = service.install(pack);
            DataPackApplyResult result = service.apply(handle);
            return "validation="
                + report.valid()
                + "/errors="
                + report.errors().size()
                + "/warnings="
                + report.warnings().size()
                + ", status="
                + result.status()
                + ", enabled="
                + handle.enabled()
                + ", installed="
                + handle.installedPath()
                + ", message=["
                + result.message()
                + "]";
        }
    }

    /**
     * 数据包状态摘要：已安装、已启用与函数数量。
     */
    private String runDataPackStatusProbe() {
        DataPackService service = (DataPackService)Octant.api().services().find(DataPackService.class).orElse(null);
        if (service == null) {
            return "disabled";
        } else {
            DataPackHandle handle = (DataPackHandle)service.find("probe_datapack").orElse(null);
            String detail = describeHandle(handle);
            String classpath = describeHandle((DataPackHandle)service.find("classpath_probe").orElse(null));
            String reload = describeHandle((DataPackHandle)service.find("probe_reload").orElse(null));
            String zip = describeHandle((DataPackHandle)service.find("probe_zip").orElse(null));
            String furniture = describeHandle((DataPackHandle)service.find("probe_furniture").orElse(null));
            return "packs="
                + service.packs().size()
                + ", probe=["
                + detail
                + "], classpath=["
                + classpath
                + "], zip=["
                + zip
                + "], reload=["
                + reload
                + "], furniture=["
                + furniture
                + "]";
        }
    }

    /**
     * 资源包生成、模型数据分配与家具包安装。
     */
    private String runResourcePackProbe() {
        ResourcePackService packs = (ResourcePackService)Octant.api().services().find(ResourcePackService.class).orElse(null);
        if (packs == null) {
            return "disabled";
        } else {
            ModelDataAllocator allocator = (ModelDataAllocator)Octant.api().services().find(ModelDataAllocator.class).orElse(null);
            int modelData = -1;
            boolean stable = false;
            if (allocator != null) {
                modelData = allocator.allocate("octant", "probe_chair");
                int again = allocator.allocate("octant", "probe_chair");
                stable = modelData == again && allocator.find("octant", "probe_chair").orElse(-1) == modelData;
            }

            byte[] texture;
            try {
                texture = createProbeTexture();
            } catch (IOException iOException10) {
                return "texture-error=" + iOException10.getMessage();
            }

            ResourcePack pack = ResourcePackBuilder.named("probe_resourcepack")
                .packFormat(75)
                .supportedFormats(75, 99)
                .description("Octant furniture resource pack probe")
                .itemModel("octant", "probe_chair", "octant:item/probe_chair")
                .itemGeneratedModel("octant", "item/probe_chair", "octant:item/probe_chair")
                .texture("octant", "item/probe_chair", texture)
                .build();
            ResourcePackHandle packHandle = packs.build(pack);
            String packDetail = describeResourcePack(packHandle);
            DataPackService dataPacks = (DataPackService)Octant.api().services().find(DataPackService.class).orElse(null);
            if (dataPacks == null) {
                return "resourcepack="
                    + packHandle.status()
                    + ", "
                    + packDetail
                    + ", sha1="
                    + packHandle.sha1()
                    + ", bytes="
                    + packHandle.size()
                    + ", model-data="
                    + modelData
                    + "/stable="
                    + stable
                    + ", datapack=disabled";
            } else {
                DataPack dataPack = DataPackBuilder.named("probe_furniture")
                    .namespace("probe")
                    .packFormat(94)
                    .supportedFormats(94, 121)
                    .description("Octant furniture datapack probe")
                    .function("give_chair", fn -> fn.line("give @s minecraft:paper[minecraft:item_model=\"octant:probe_chair\"]"))
                    .function("init", fn -> fn.line("say Octant furniture datapack loaded"))
                    .functionTag(FunctionTag.LOAD, new String[]{"probe:init"})
                    .build();
                DataPackHandle handle = dataPacks.install(dataPack);
                DataPackApplyResult result = dataPacks.apply(handle);
                return "resourcepack="
                    + packHandle.status()
                    + ", "
                    + packDetail
                    + ", sha1="
                    + packHandle.sha1()
                    + ", bytes="
                    + packHandle.size()
                    + ", model-data="
                    + modelData
                    + "/stable="
                    + stable
                    + ", datapack="
                    + result.status()
                    + ", enabled="
                    + handle.enabled()
                    + ", installed="
                    + handle.installedPath()
                    + ", message=["
                    + result.message()
                    + "]";
            }
        }
    }

    private static String describeResourcePack(ResourcePackHandle handle) {
        if (handle != null && handle.successful() && handle.path() != null) {
            try {
                String failure;
                try (ZipFile zip = new ZipFile(handle.path().toFile())) {
                    String meta = "";
                    if (zip.getEntry("pack.mcmeta") != null) {
                        try (InputStream input = zip.getInputStream(zip.getEntry("pack.mcmeta"))) {
                            meta = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                        }
                    }

                    boolean item = zip.getEntry("assets/octant/items/probe_chair.json") != null;
                    boolean model = zip.getEntry("assets/octant/models/item/probe_chair.json") != null;
                    boolean texture = zip.getEntry("assets/octant/textures/item/probe_chair.png") != null;
                    failure = "zip="
                        + handle.path().getFileName()
                        + ", entries="
                        + zip.size()
                        + ", mcmeta="
                        + !meta.isEmpty()
                        + "/format="
                        + (meta.contains("\"min_format\"") || meta.contains("\"pack_format\""))
                        + ", item="
                        + item
                        + ", model="
                        + model
                        + ", texture="
                        + texture;
                }

                return failure;
            } catch (IOException iOException11) {
                return "zip-error=" + iOException11.getMessage();
            }
        } else {
            return "zip=missing";
        }
    }

    private static byte[] createProbeTexture() throws IOException {
        BufferedImage image = new BufferedImage(16, 16, 2);
        Graphics2D graphics = image.createGraphics();

        try {
            graphics.setColor(new Color(15245658));
            graphics.fillRect(4, 2, 8, 4);
            graphics.setColor(new Color(16171130));
            graphics.fillRect(3, 6, 10, 4);
            graphics.setColor(new Color(9067058));
            graphics.fillRect(3, 10, 2, 4);
            graphics.fillRect(11, 10, 2, 4);
            graphics.setColor(new Color(6044450));
            graphics.drawRect(2, 5, 12, 6);
        } finally {
            graphics.dispose();
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("no PNG writer available");
        } else {
            return output.toByteArray();
        }
    }

    private static final String ASSET_PROBE_MANIFEST = "schema-version: 1\n"
        + "manifest: probe_assets\n"
        + "title: \"Octant 资产预览探针\"\n"
        + "items:\n"
        + "  - id: octant:probe_blade\n"
        + "    display-name: \"试炼之刃\"\n"
        + "    rarity: legendary\n"
        + "  - id: octant:probe_lantern\n"
        + "    display-name: \"幽光提灯\"\n"
        + "    rarity: epic\n"
        + "  - id: octant:probe_pebble\n"
        + "    display-name: \"河岸石子\"\n"
        + "    rarity: common\n";

    /**
     * 资产清单、v1 校验与 contact sheet；同时覆盖缺失/孤儿/画布/透明通道与清单负样本。
     */
    private String runAssetsProbe() {
        ResourcePackAssetService assets = Octant.api().services().find(ResourcePackAssetService.class).orElse(null);
        if (assets == null) {
            return "disabled";
        }
        try {
            AssetItem blade = new AssetItem("octant:probe_blade", "试炼之刃", AssetRarity.LEGENDARY);
            AssetItem lantern = new AssetItem("octant:probe_lantern", "幽光提灯", AssetRarity.EPIC);
            AssetItem pebble = new AssetItem("octant:probe_pebble", "河岸石子", AssetRarity.COMMON);
            AssetManifest manifest = new AssetManifest("probe_assets", "Octant 资产预览探针",
                List.of(blade, lantern, pebble));
            Map<String, Integer> sizes = new LinkedHashMap<>();
            sizes.put(blade.id(), 16);
            sizes.put(lantern.id(), 32);
            sizes.put(pebble.id(), 64);
            ResourcePackBuilder builder = ResourcePackBuilder.named("probe_assets")
                .packFormat(75)
                .supportedFormats(75, 99)
                .description("Octant asset pipeline probe");
            for (AssetItem item : manifest.items()) {
                builder.itemModel(item.namespace(), item.path(), item.modelId());
                builder.itemGeneratedModel(item.namespace(), "item/" + item.path(), item.textureId());
                builder.texture(item.namespace(), "item/" + item.path(), createAssetTexture(sizes.get(item.id())));
            }
            ResourcePack pack = builder.build();
            AssetValidationReport report = assets.validate(manifest, pack);
            Path previewDir = this.getDataFolder().toPath().resolve("resourcepacks").resolve("preview");
            Files.createDirectories(previewDir);
            Path preview = assets.writeContactSheet(manifest, pack, report,
                previewDir.resolve("probe_assets.html"));
            String html = Files.readString(preview, StandardCharsets.UTF_8);
            int previewCards = countLiteral(html, "class=\"asset-card\"");
            int previewImages = countLiteral(html, "class=\"pixel\"");
            boolean previewOk = previewCards == 3
                && previewImages == 3
                && html.contains("OCTANT ASSET CONTACT SHEET")
                && html.contains("V1")
                && html.contains("试炼之刃")
                && html.contains("幽光提灯")
                && html.contains("河岸石子")
                && html.contains("#F59E0B")
                && html.contains("校验通过 VALID")
                && html.contains("data:image/png;base64,");

            Path manifestFile = previewDir.resolve("probe_assets.yml");
            Files.writeString(manifestFile, ASSET_PROBE_MANIFEST, StandardCharsets.UTF_8);
            AssetManifest loaded = assets.loadManifest(manifestFile);
            boolean manifestOk = manifest.equals(loaded) && loaded.items().size() == 3;

            Path invalidFile = previewDir.resolve("probe_assets-invalid.yml");
            Files.writeString(invalidFile,
                "schema-version: 2\nmanifest: bad\ntitle: \"Bad\"\nitems:\n  - id: octant:bad\n    display-name: \"Bad\"\n    rarity: rare\n",
                StandardCharsets.UTF_8);
            boolean manifestInvalid = false;
            try {
                assets.loadManifest(invalidFile);
            } catch (IllegalArgumentException expected) {
                manifestInvalid = true;
            }

            AssetItem missingItem = new AssetItem("octant:missing_asset", "缺失样本", AssetRarity.RARE);
            ResourcePack missingPack = ResourcePackBuilder.named("probe_missing")
                .packFormat(75)
                .description("missing asset probe")
                .build();
            AssetValidationReport missingReport = assets.validate(
                new AssetManifest("probe_missing", "缺失样本", List.of(missingItem)), missingPack);
            int missing = (missingReport.hasIssue("MISSING_ITEM_DEFINITION") ? 1 : 0)
                + (missingReport.hasIssue("MISSING_MODEL") ? 1 : 0)
                + (missingReport.hasIssue("MISSING_TEXTURE") ? 1 : 0);

            ResourcePack orphanWithExtra = ResourcePackBuilder.named("probe_orphan")
                .packFormat(75)
                .description("orphan texture probe")
                .itemModel(lantern.namespace(), lantern.path(), lantern.modelId())
                .itemGeneratedModel(lantern.namespace(), "item/" + lantern.path(), lantern.textureId())
                .texture(lantern.namespace(), "item/" + lantern.path(), createAssetTexture(32))
                .texture("octant", "item/orphan_pixel", createAssetTexture(16))
                .build();
            AssetValidationReport orphanReport = assets.validate(
                new AssetManifest("probe_orphan", "孤儿贴图", List.of(lantern)), orphanWithExtra);
            int orphan = orphanReport.count("ORPHAN_TEXTURE");
            boolean orphanOk = orphan == 1 && orphanReport.valid();

            AssetItem badge = new AssetItem("octant:probe_badge", "小徽记", AssetRarity.UNCOMMON);
            ResourcePack canvasPack = buildSingleAssetPack("probe_canvas", badge, createAssetTexture(8));
            boolean canvasOk = assets.validate(
                new AssetManifest("probe_canvas", "画布样本", List.of(badge)), canvasPack)
                .hasIssue("TEXTURE_CANVAS_SIZE");

            AssetItem opaque = new AssetItem("octant:probe_opaque", "不透明样本", AssetRarity.COMMON);
            ResourcePack alphaPack = buildSingleAssetPack("probe_alpha", opaque, createAssetOpaqueTexture(16));
            boolean alphaOk = assets.validate(
                new AssetManifest("probe_alpha", "透明样本", List.of(opaque)), alphaPack)
                .hasIssue("TEXTURE_NO_ALPHA");

            boolean valid = report.valid()
                && report.errorCount() == 0
                && report.warningCount() == 0
                && report.items() == 3
                && report.textures() == 3;
            boolean passed = valid
                && manifestOk
                && previewOk
                && manifestInvalid
                && missing == 3
                && orphanOk
                && canvasOk
                && alphaOk;
            return "passed=" + passed
                + ", manifest=" + loaded.items().size() + "/" + manifest.items().size()
                + ", valid=" + valid
                + ", issues=" + report.issues().size()
                + ", errors=" + report.errorCount()
                + ", warnings=" + report.warningCount()
                + ", items=" + report.items()
                + ", textures=" + report.textures()
                + ", types=16/32/64"
                + ", preview=" + (previewOk ? "ok" : "failed")
                + ", previewCards=" + previewCards
                + ", previewImages=" + previewImages
                + ", missing=" + missing
                + ", orphan=" + orphan
                + ", canvas=" + (canvasOk ? "TEXTURE_CANVAS_SIZE" : "none")
                + ", alpha=" + (alphaOk ? "TEXTURE_NO_ALPHA" : "none")
                + ", manifestInvalid=" + manifestInvalid;
        } catch (IOException | RuntimeException error) {
            return "passed=false, error=" + error.getClass().getSimpleName() + ": "
                + firstLine(error.getMessage());
        }
    }

    /**
     * 时间线求值/缓动/播放句柄、粒子预设库与负样本；所有临时定义与句柄在返回前清理。
     */
    private String runAnimationProbe() {
        AnimationService animations = Octant.api().services().find(AnimationService.class).orElse(null);
        ParticlePresetService presets = Octant.api().services().find(ParticlePresetService.class).orElse(null);
        if (animations == null || presets == null) {
            return "disabled";
        }
        try {
            boolean capability = Octant.api().capabilities().has(Capability.ANIMATION);
            AnimationLimits limits = animations.limits();
            boolean limitsOk = limits != null
                && limits.maxTracks() > 0
                && limits.maxKeyframesPerTrack() > 0
                && limits.maxDurationTicks() > 0L
                && limits.maxActivePlaybacks() > 0
                && limits.maxParticlesPerPlay() > 0;
            boolean serviceOk = capability && limitsOk;

            List<String> expectedPresets = List.of(
                "octant:flame-ring",
                "octant:ember-spiral",
                "octant:flame-burst",
                "octant:arcane-sphere",
                "octant:soul-helix",
                "octant:frost-ring"
            );
            boolean presetsOk = presets.ids().containsAll(expectedPresets);
            boolean shapesOk = presets.find("flame-ring").map(preset -> preset.shape() == ParticleShape.RING).orElse(false)
                && presets.find("ember-spiral").map(preset -> preset.shape() == ParticleShape.HELIX).orElse(false)
                && presets.find("flame-burst").map(preset -> preset.shape() == ParticleShape.POINT).orElse(false)
                && presets.find("arcane-sphere").map(preset -> preset.shape() == ParticleShape.SPHERE).orElse(false);
            boolean demoOk = animations.find("octant:demo_cast")
                    .map(definition -> definition.durationTicks() == 20L && !definition.loop() && definition.tracks().size() == 2)
                    .orElse(false)
                && animations.find("octant:demo_pulse")
                    .map(definition -> definition.durationTicks() == 10L && definition.loop() && definition.tracks().size() == 1)
                    .orElse(false);

            boolean easingOk = animationNear(Easing.LINEAR.apply(0.3D), 0.3D)
                && animationNear(Easing.STEP.apply(0.999D), 0.0D)
                && animationNear(Easing.STEP.apply(1.0D), 1.0D)
                && animationNear(Easing.EASE_IN.apply(0.5D), 0.25D)
                && animationNear(Easing.EASE_OUT.apply(0.5D), 0.75D)
                && animationNear(Easing.EASE_IN_OUT.apply(0.25D), 0.125D)
                && animationNear(Easing.EASE_IN_OUT.apply(0.5D), 0.5D)
                && Easing.parse("ease-in-out") == Easing.EASE_IN_OUT;

            AnimationDefinition timeline = new AnimationDefinition("octant:probe_timeline", 20L, false, 10, List.of(
                new AnimationTrack("radius", List.of(
                    new AnimationKeyframe(0L, 0.5D),
                    new AnimationKeyframe(10L, 1.5D, Easing.EASE_IN),
                    new AnimationKeyframe(20L, 2.5D, Easing.EASE_OUT))),
                new AnimationTrack("glow", List.of(
                    new AnimationKeyframe(0L, 0.0D),
                    new AnimationKeyframe(20L, 10.0D, Easing.EASE_IN_OUT))),
                new AnimationTrack("fade", List.of(
                    new AnimationKeyframe(0L, 1.0D),
                    new AnimationKeyframe(10L, 0.0D, Easing.STEP)))));
            AnimationDefinition loopDefinition = new AnimationDefinition("octant:probe_loop", 10L, true, 0, List.of(
                new AnimationTrack("scale", List.of(
                    new AnimationKeyframe(0L, 1.0D),
                    new AnimationKeyframe(10L, 2.0D)))));
            animations.register(timeline);
            animations.register(loopDefinition);

            AnimationSample start = animations.evaluate("octant:probe_timeline", 0L);
            AnimationSample mid = animations.evaluate("octant:probe_timeline", 5L);
            AnimationSample atTen = animations.evaluate("octant:probe_timeline", 10L);
            AnimationSample atFifteen = animations.evaluate("octant:probe_timeline", 15L);
            AnimationSample end = animations.evaluate("octant:probe_timeline", 20L);
            AnimationSample beyond = animations.evaluate("octant:probe_timeline", 25L);
            boolean evaluateOk = start.tick() == 0L && !start.finished()
                && animationSampleNear(start, "radius", 0.5D)
                && animationSampleNear(start, "glow", 0.0D)
                && animationSampleNear(start, "fade", 1.0D)
                && animationSampleNear(mid, "radius", 0.75D)
                && animationSampleNear(mid, "glow", 1.25D)
                && animationSampleNear(mid, "fade", 1.0D)
                && animationSampleNear(atTen, "radius", 1.5D)
                && animationSampleNear(atTen, "glow", 5.0D)
                && animationSampleNear(atTen, "fade", 0.0D)
                && animationSampleNear(atFifteen, "radius", 2.25D)
                && end.tick() == 20L && end.finished()
                && animationSampleNear(end, "radius", 2.5D)
                && animationSampleNear(end, "glow", 10.0D)
                && beyond.tick() == 20L && beyond.finished()
                && animationSampleNear(beyond, "radius", 2.5D);

            AnimationSample loopMid = animations.evaluate("octant:probe_loop", 15L);
            AnimationSample loopWrap = animations.evaluate("octant:probe_loop", 20L);
            boolean loopOk = loopMid.tick() == 5L && !loopMid.finished()
                && animationSampleNear(loopMid, "scale", 1.5D)
                && loopWrap.tick() == 0L && !loopWrap.finished()
                && animationSampleNear(loopWrap, "scale", 1.0D);

            String scope = "probe:animation:startup";
            AnimationHandle low = animations.play("octant:probe_timeline", scope, 5, null);
            boolean lowStarted = low.active();
            String conflictCode = animationErrorCode(() -> animations.play("octant:probe_timeline", scope, 4, null));
            boolean lowerRejected = low.active();
            AnimationHandle high = animations.play("octant:probe_timeline", scope, 6, null);
            boolean conflictOk = lowStarted
                && "ANIMATION_CONFLICT".equals(conflictCode)
                && lowerRejected
                && !low.active()
                && high.active();
            boolean stoppedOk = high.stop() && !high.stop() && !high.active() && animations.active().isEmpty();

            ResolvedParticlePreset alias = presets.resolve("flame-ring");
            boolean aliasOk = "octant:flame-ring".equals(alias.presetId())
                && alias.shape() == ParticleShape.RING
                && "flame".equals(alias.particle())
                && alias.count() == 24
                && animationNear(alias.radius(), 1.5D)
                && animationNear(alias.speed(), 0.01D);

            ResolvedParticlePreset override = presets.resolve("ember-spiral", Map.of(
                "count", 120,
                "radius", 5.0D,
                "particle", "soul_fire_flame"
            ));
            boolean overrideOk = "octant:ember-spiral".equals(override.presetId())
                && override.shape() == ParticleShape.HELIX
                && "soul_fire_flame".equals(override.particle())
                && override.count() == 120
                && animationNear(override.radius(), 5.0D)
                && animationNear(override.height(), 2.4D)
                && animationNear(override.turns(), 2.0D);

            boolean enumOk = true;
            for (String presetId : expectedPresets) {
                ResolvedParticlePreset resolved = presets.resolve(presetId);
                try {
                    Particle.valueOf(resolved.particle().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException error) {
                    enumOk = false;
                }
            }

            String unknownCode = animationErrorCode(() -> presets.resolve("missing"));
            String paramUnknownCode = animationErrorCode(() -> presets.resolve("flame-ring", Map.of("foo", 1)));
            String paramInvalidCode = animationErrorCode(() -> presets.resolve("flame-ring", Map.of("count", 0)));
            String presetLimitCode = animationErrorCode(() -> presets.resolve("flame-ring", Map.of("count", 300)));
            boolean codesOk = "PRESET_UNKNOWN".equals(unknownCode)
                && "PRESET_PARAMETER_UNKNOWN".equals(paramUnknownCode)
                && "PRESET_PARAMETER_INVALID".equals(paramInvalidCode)
                && "PRESET_LIMIT".equals(presetLimitCode);

            boolean removedTimeline = animations.unregister("octant:probe_timeline");
            boolean removedLoop = animations.unregister("octant:probe_loop");
            boolean cleanupOk = removedTimeline && removedLoop && animations.active().isEmpty();

            boolean passed = capability && serviceOk && presetsOk && shapesOk && demoOk && easingOk
                && evaluateOk && loopOk && conflictOk && stoppedOk && limitsOk && aliasOk
                && overrideOk && enumOk && codesOk && cleanupOk;
            return "passed=" + passed
                + ", cap=" + capability
                + ", service=" + serviceOk
                + ", presets=" + presetsOk
                + ", shapes=" + shapesOk
                + ", demo=" + demoOk
                + ", easing=" + easingOk
                + ", evaluate=" + evaluateOk
                + ", loop=" + loopOk
                + ", conflict=" + conflictOk
                + ", stopped=" + stoppedOk
                + ", limits=" + limitsOk
                + ", alias=" + aliasOk
                + ", override=" + overrideOk
                + ", enum=" + enumOk
                + ", unknown=" + unknownCode
                + ", paramUnknown=" + paramUnknownCode
                + ", paramInvalid=" + paramInvalidCode
                + ", presetLimit=" + presetLimitCode
                + ", cleanup=" + cleanupOk
                + ", active=" + animations.active().size();
        } catch (RuntimeException error) {
            animations.stopAll();
            animations.unregister("octant:probe_timeline");
            animations.unregister("octant:probe_loop");
            return "passed=false, error=" + error.getClass().getSimpleName() + ": " + firstLine(error.getMessage());
        }
    }

    /**
     * 真实玩家运行探针：启动 3 tick 时间线验证逐 tick 帧、结束态与冲突拒绝，
     * 并通过 action 的 particle 阶段实际解析/执行库预设与未知预设拒绝。
     */
    private void startAnimationRunProbe(UUID playerId) {
        AnimationService animations = Octant.api().services().find(AnimationService.class).orElse(null);
        ParticlePresetService presets = Octant.api().services().find(ParticlePresetService.class).orElse(null);
        ActionService action = Octant.api().services().find(ActionService.class).orElse(null);
        if (animations == null || presets == null || action == null) {
            this.getLogger().warning("Animation run probe: passed=false, error=disabled");
            return;
        }
        try {
            AnimationDefinition runDefinition = new AnimationDefinition("octant:probe_run", 3L, false, 20, List.of(
                new AnimationTrack("radius", List.of(
                    new AnimationKeyframe(0L, 0.5D),
                    new AnimationKeyframe(3L, 2.0D, Easing.EASE_OUT)))));
            animations.register(runDefinition);

            ActionLine validLine = action.compiler().compile(new ActionDefinition(
                "probe/animation_preset", "probe", "probe",
                scriptDocument(scriptMap("particle", scriptMap(
                    "preset", "ember-spiral", "count", 12, "radius", 1.0D)))));
            ActionResult validResult = action.runner().run(new ActionContext(
                playerId, null, "", "probe", Map.of(), Map.of()), validLine);
            boolean actionOk = validResult.success()
                && validResult.trace().stream().anyMatch(line -> line.contains("particle preset=octant:ember-spiral"));

            ActionLine aliasLine = action.compiler().compile(new ActionDefinition(
                "probe/animation_alias", "probe", "probe",
                scriptDocument(scriptMap("particle", scriptMap(
                    "preset", "flame-ring", "count", 8, "radius", 1.0D)))));
            ActionResult aliasResult = action.runner().run(new ActionContext(
                playerId, null, "", "probe", Map.of(), Map.of()), aliasLine);
            boolean aliasOk = aliasResult.success()
                && aliasResult.trace().stream().anyMatch(line -> line.contains("particle preset=octant:flame-ring"));

            ActionLine invalidLine = action.compiler().compile(new ActionDefinition(
                "probe/animation_invalid", "probe", "probe",
                scriptDocument(scriptMap("particle", scriptMap("preset", "missing")))));
            ActionResult invalidResult = action.runner().run(new ActionContext(
                playerId, null, "", "probe", Map.of(), Map.of()), invalidLine);
            boolean invalidOk = invalidResult.failure() == ActionFailure.STAGE_FAILED;

            AnimationDefinition loopRun = new AnimationDefinition("octant:probe_run_loop", 3L, true, 0, List.of(
                new AnimationTrack("radius", List.of(
                    new AnimationKeyframe(0L, 0.5D),
                    new AnimationKeyframe(3L, 1.0D)))));
            animations.register(loopRun);
            ActionLine timelineLine = action.compiler().compile(new ActionDefinition(
                "probe/animation_timeline", "probe", "probe",
                scriptDocument(scriptMap("timeline", scriptMap(
                    "animation", "octant:probe_run",
                    "preset", "ember-spiral",
                    "every", 2,
                    "bindings", scriptMap("radius", "radius"),
                    "sounds", List.of(scriptMap(
                        "at", 0,
                        "key", "entity.experience_orb.pickup",
                        "volume", 0.5D,
                        "pitch", 1.2D)))))));
            ActionResult timelineResult = action.runner().run(new ActionContext(
                playerId, null, "", "probe", Map.of(), Map.of()), timelineLine);
            boolean timelineOk = timelineResult.success()
                && timelineResult.scheduled()
                && animations.active().size() == 1
                && timelineResult.trace().stream().anyMatch(line -> line.contains(
                    "timeline animation=octant:probe_run preset=octant:ember-spiral bindings=1 every=2 ticks=3 sounds=1"))
                && timelineResult.trace().stream().anyMatch(line -> line.contains(
                    "timeline sound key=entity.experience_orb.pickup tick=0 volume=0.5 pitch=1.2 centers="));
            ActionLine timelineLoopLine = action.compiler().compile(new ActionDefinition(
                "probe/animation_timeline_loop", "probe", "probe",
                scriptDocument(scriptMap("timeline", scriptMap(
                    "animation", "octant:probe_run_loop",
                    "preset", "ember-spiral",
                    "bindings", scriptMap("radius", "radius"))))));
            ActionResult timelineLoopResult = action.runner().run(new ActionContext(
                playerId, null, "", "probe", Map.of(), Map.of()), timelineLoopLine);
            boolean timelineLoopOk = timelineLoopResult.failure() == ActionFailure.STAGE_FAILED;
            animations.unregister("octant:probe_run_loop");

            String scope = "probe:player:" + playerId;
            AnimationRunCapture capture = new AnimationRunCapture();
            AnimationHandle handle = animations.play("octant:probe_run", scope, 20, capture::onFrame);
            String conflictCode = animationErrorCode(() -> animations.play("octant:probe_run", scope, 19, null));
            boolean rejected = "ANIMATION_CONFLICT".equals(conflictCode);
            boolean initial = capture.frames == 1 && capture.lastElapsed == 0L
                && animationNear(capture.lastValue, 0.5D);

            this.getServer().getScheduler().runTaskLater(this, () -> {
                String result;
                try {
                    boolean completed = !handle.active() && animations.active().isEmpty();
                    boolean cleaned = animations.unregister("octant:probe_run");
                    boolean playOk = initial
                        && capture.frames == 4
                        && capture.stateOk
                        && capture.lastFinished
                        && capture.lastTick == 3L
                        && capture.lastElapsed == 3L
                        && animationNear(capture.lastValue, 2.0D);
                    boolean inactive = completed && cleaned && animations.active().isEmpty();
                    boolean passed = playOk && inactive && rejected && actionOk && aliasOk && invalidOk
                        && timelineOk && timelineLoopOk && cleaned;
                    result = "passed=" + passed
                        + ", play=" + playOk
                        + ", frames=" + capture.frames
                        + ", finished=" + capture.lastFinished
                        + ", finalValue=" + Double.toString(capture.lastValue)
                        + ", elapsed=" + capture.lastElapsed
                        + ", inactive=" + inactive
                        + ", rejected=" + rejected
                        + ", action=" + (actionOk ? "ok" : "failed")
                        + ", alias=" + (aliasOk ? "ok" : "failed")
                        + ", actionInvalid=" + invalidResult.failure()
                        + ", timeline=" + (timelineOk ? "ok" : "failed")
                        + ", timelineLoop=" + timelineLoopResult.failure()
                        + ", active=" + animations.active().size()
                        + ", cleaned=" + cleaned;
                } catch (RuntimeException error) {
                    animations.unregister("octant:probe_run");
                    animations.unregister("octant:probe_run_loop");
                    animations.stopAll();
                    result = "passed=false, error=" + error.getClass().getSimpleName()
                        + ": " + firstLine(error.getMessage());
                }
                if (result.startsWith("passed=true")) {
                    this.getLogger().info("Animation run probe: " + result);
                } else {
                    this.getLogger().warning("Animation run probe: " + result);
                }
            }, 10L);
        } catch (RuntimeException error) {
            animations.unregister("octant:probe_run");
            animations.unregister("octant:probe_run_loop");
            animations.stopAll();
            String result = "passed=false, error=" + error.getClass().getSimpleName()
                + ": " + firstLine(error.getMessage());
            this.getLogger().warning("Animation run probe: " + result);
        }
    }

    private static final class AnimationRunCapture {
        int frames;
        long lastElapsed;
        long lastTick;
        boolean lastFinished;
        boolean stateOk = true;
        double lastValue = Double.NaN;

        void onFrame(AnimationHandle handle, AnimationSample sample) {
            frames++;
            lastElapsed = handle.elapsedTicks();
            lastTick = sample.tick();
            lastFinished = sample.finished();
            lastValue = sample.values().getOrDefault("radius", Double.NaN);
            if (sample.finished()) {
                if (handle.active()) {
                    stateOk = false;
                }
            } else if (!handle.active()) {
                stateOk = false;
            }
        }
    }

    private static String animationErrorCode(Runnable action) {
        try {
            action.run();
            return "none";
        } catch (AnimationException expected) {
            return expected.code();
        } catch (RuntimeException other) {
            return other.getClass().getSimpleName();
        }
    }

    private static boolean animationNear(double actual, double expected) {
        return Math.abs(actual - expected) <= 1.0e-9D;
    }

    private static boolean animationSampleNear(AnimationSample sample, String track, double expected) {
        Double value = sample.values().get(track);
        return value != null && animationNear(value, expected);
    }

    private static ResourcePack buildSingleAssetPack(String packId, AssetItem item, byte[] png) {
        return ResourcePackBuilder.named(packId)
            .packFormat(75)
            .description("asset probe: " + packId)
            .itemModel(item.namespace(), item.path(), item.modelId())
            .itemGeneratedModel(item.namespace(), "item/" + item.path(), item.textureId())
            .texture(item.namespace(), "item/" + item.path(), png)
            .build();
    }

    private static int countLiteral(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        int newline = text.indexOf('\n');
        return (newline >= 0 ? text.substring(0, newline) : text).trim();
    }

    private static byte[] createAssetTexture(int size) throws IOException {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            int unit = Math.max(1, size / 16);
            graphics.setColor(new Color(0x1D4ED8));
            graphics.fillRect(3 * unit, 2 * unit, 10 * unit, 4 * unit);
            graphics.setColor(new Color(0x60A5FA));
            graphics.fillRect(4 * unit, 3 * unit, 8 * unit, 2 * unit);
            graphics.setColor(new Color(0x1E3A8A));
            graphics.fillRect(5 * unit, 7 * unit, 6 * unit, 5 * unit);
            graphics.setColor(new Color(0xBFDBFE));
            graphics.fillRect(7 * unit, 4 * unit, 2 * unit, 8 * unit);
            graphics.setColor(new Color(0x0F172A));
            graphics.drawRect(2 * unit, 1 * unit, 12 * unit, 14 * unit);
        } finally {
            graphics.dispose();
        }
        return pngBytes(image);
    }

    private static byte[] createAssetOpaqueTexture(int size) throws IOException {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(0x808080));
            graphics.fillRect(0, 0, size, size);
        } finally {
            graphics.dispose();
        }
        return pngBytes(image);
    }

    private static byte[] pngBytes(BufferedImage image) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("no PNG writer available");
        }
        return output.toByteArray();
    }

    private static String describeHandle(DataPackHandle handle) {
        return handle == null
            ? "missing"
            : "status=" + handle.status() + ", enabled=" + handle.enabled() + ", staged=" + handle.stagedPath() + ", installed=" + handle.installedPath();
    }

    private static int countClicks(Component component) {
        return countStyle(component, true);
    }

    private static int countHovers(Component component) {
        return countStyle(component, false);
    }

    private static int countStyle(Component component, boolean click) {
        if (component == null) {
            return 0;
        } else {
            int count = 0;
            if (click ? component.style().clickEvent() != null : component.style().hoverEvent() != null) {
                count++;
            }

            for (Component child : component.children()) {
                count += countStyle(child, click);
            }

            return count;
        }
    }

    private static int countColors(Component component) {
        if (component == null) {
            return 0;
        } else {
            int count = component.style().color() != null ? 1 : 0;

            for (Component child : component.children()) {
                count += countColors(child);
            }

            return count;
        }
    }

    // ------------------------------------------------------------------
    // 服主工具探针：/octant doctor / dump / flush / reload all / 权限
    // ------------------------------------------------------------------

    /**
     * 直接通过 CommandMap 调起已注册的 /octant 命令，用动态代理 CommandSender
     * 捕获 sendMessage 输出：既能逐字断言 doctor 判定、dump 内容与权限拒绝，
     * 又不依赖控制台日志格式，也不会把探针输出写进真实控制台。
     */
    private String runOpsProbe() {
        Command octant = this.commandMap().getCommand("octant");
        if (octant == null) {
            return "passed=false, reason=no-octant-command";
        }
        CaptureProbeSender admin = this.captureSender(true);
        CaptureProbeSender guest = this.captureSender(false);
        File octantFolder = new File(this.getDataFolder().getParentFile(), "Octant");
        Path dumps = octantFolder.toPath().resolve("dumps");

        List<String> rootTab = octant.tabComplete(admin.sender, "octant", new String[]{""});
        List<String> reloadTab = octant.tabComplete(admin.sender, "octant", new String[]{"reload", ""});
        boolean tab = rootTab.contains("doctor") && rootTab.contains("dump") && rootTab.contains("flush")
                && reloadTab.contains("all");

        // 权限：没有 octant.admin 的 sender 既看不到检查结果，也不能触发 dump 写盘。
        long dumpsBeforeDenied = this.countDumpFiles(dumps);
        String deniedDoctor = this.octantCommand(octant, guest, "doctor");
        String deniedDump = this.octantCommand(octant, guest, "dump");
        boolean permDenied = deniedDoctor.contains("没有权限") && !deniedDoctor.contains("verdict=")
                && deniedDump.contains("没有权限")
                && this.countDumpFiles(dumps) == dumpsBeforeDenied;

        String doctorText = this.octantCommand(octant, admin, "doctor");
        boolean doctorVerdict = doctorText.contains("verdict=PASS");
        boolean doctorChecks = doctorText.contains("[PASS] platform")
                && doctorText.contains("[PASS] java")
                && doctorText.contains("[PASS] config")
                && doctorText.contains("[PASS] modules")
                && doctorText.contains("[PASS] capabilities")
                && doctorText.contains("[PASS] libs")
                && doctorText.contains("[PASS] data")
                && doctorText.contains("[PASS] tx")
                && doctorText.contains("[PASS] folder")
                && !doctorText.contains("[FAIL]") && !doctorText.contains("[WARN]");
        String doctor = doctorVerdict && doctorChecks ? "PASS" : "FAIL";

        String flushText = this.octantCommand(octant, admin, "flush");
        boolean flush = flushText.contains("flush: data=ok")
                && (flushText.contains("tx-journal=flushed(") || flushText.contains("tx-journal=off"));

        String dumpText = this.octantCommand(octant, admin, "dump");
        Matcher matcher = Pattern.compile("dump: (dumps/octant-dump-[0-9A-Za-z-]+\\.txt)").matcher(dumpText);
        boolean dumpWritten = false;
        boolean dumpContent = false;
        boolean dumpRedacted = false;
        int dumpLines = 0;
        if (matcher.find()) {
            Path file = octantFolder.toPath().resolve(matcher.group(1));
            if (Files.isRegularFile(file)) {
                dumpWritten = true;
                try {
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    dumpLines = content.split("\n").length;
                    String lower = content.toLowerCase(java.util.Locale.ROOT);
                    dumpContent = content.startsWith("octant-dump: 1\n")
                            && content.contains("doctor: PASS")
                            && content.contains("[doctor]")
                            && content.contains("[capabilities]")
                            && content.contains("[modules]") && content.contains("kernel=ENABLED")
                            && content.contains("[config]") && content.contains("octant: schema=1")
                            && content.contains("[libs]") && content.contains("[data]")
                            && content.contains("[tx]") && content.contains("[log]");
                    File serverRoot = octantFolder.getAbsoluteFile().getParentFile().getParentFile();
                    String root = serverRoot.getAbsolutePath();
                    dumpRedacted = !content.contains(root)
                            && !content.contains(root.replace('\\', '/'))
                            && !content.contains(this.getDataFolder().getAbsolutePath())
                            && !lower.contains("mysql.password")
                            && !lower.contains("mysql.host")
                            && !lower.contains("mysql.username");
                    Files.deleteIfExists(file);
                } catch (IOException error) {
                    dumpWritten = false;
                }
            }
        }
        boolean dump = dumpWritten && dumpContent && dumpRedacted;

        // reload all 的安全边界：未知模块（如 data）必须被拒绝并提示 /octant flush。
        String reloadBad = this.octantCommand(octant, admin, "reload", "data");
        boolean reloadBoundary = reloadBad.contains("只支持 reload") && reloadBad.contains("flush");
        String reloadAll = this.octantCommand(octant, admin, "reload", "all");
        boolean reloadAllOk = reloadAll.startsWith("reload all: config=snapshot")
                && (reloadAll.contains("action=") || reloadAll.contains("action=disabled"))
                && (reloadAll.contains("craft=") || reloadAll.contains("craft=disabled"));

        boolean passed = tab && permDenied && doctorVerdict && doctorChecks && flush && dump
                && reloadBoundary && reloadAllOk;
        return "passed=" + passed
                + ", doctor=" + doctor
                + ", checks=" + countPassTags(doctorText)
                + ", flush=" + flush
                + ", dump=" + dump
                + ", dumpLines=" + dumpLines
                + ", dumpRedacted=" + dumpRedacted
                + ", permDenied=" + permDenied
                + ", tab=" + tab
                + ", reloadBoundary=" + reloadBoundary
                + ", reloadAll=" + reloadAllOk;
    }

    private String octantCommand(Command octant, CaptureProbeSender capture, String... args) {
        capture.messages.clear();
        octant.execute(capture.sender, "octant", args);
        return capture.text();
    }

    private CaptureProbeSender captureSender(boolean permitted) {
        List<String> messages = new ArrayList<>();
        CommandSender sender = (CommandSender)Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "sendMessage":
                            if (args != null && args.length > 0) {
                                Object last = args[args.length - 1];
                                if (last instanceof String text) {
                                    messages.add(text);
                                } else if (last instanceof String[] lines) {
                                    messages.addAll(Arrays.asList(lines));
                                } else if (last != null) {
                                    messages.add(last.toString());
                                }
                            }
                            return null;
                        case "getName":
                            return "probe-capture";
                        case "hasPermission":
                        case "isPermissionSet":
                        case "isOp":
                            return permitted;
                        case "getServer":
                            return this.getServer();
                        case "getEffectivePermissions":
                            return Set.of();
                        case "equals":
                            return args != null && args.length == 1 && proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "toString":
                            return "ProbeCaptureSender";
                        default:
                            Class<?> type = method.getReturnType();
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type == int.class) {
                                return 0;
                            }
                            if (type == long.class) {
                                return 0L;
                            }
                            if (type == double.class) {
                                return 0.0;
                            }
                            if (type == float.class) {
                                return 0.0f;
                            }
                            if (type == short.class) {
                                return (short)0;
                            }
                            if (type == byte.class) {
                                return (byte)0;
                            }
                            if (type == char.class) {
                                return '\0';
                            }
                            return null;
                    }
                });
        return new CaptureProbeSender(sender, messages);
    }

    private long countDumpFiles(Path dumps) {
        if (!Files.isDirectory(dumps)) {
            return 0L;
        }
        try (Stream<Path> stream = Files.list(dumps)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith("octant-dump-"))
                    .count();
        } catch (IOException error) {
            return -1L;
        }
    }

    private static int countPassTags(String text) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf("[PASS] ", index)) >= 0) {
            count++;
            index += 7;
        }
        return count;
    }

    private static String stripSectionColors(String value) {
        return value == null ? "" : value.replaceAll("(?i)\u00a7[0-9a-fk-orx]", "");
    }

    /** 探针用捕获型 CommandSender：记录每条 sendMessage 输出并去掉 § 颜色码。 */
    private static final class CaptureProbeSender {
        private final CommandSender sender;
        private final List<String> messages;

        private CaptureProbeSender(CommandSender sender, List<String> messages) {
            this.sender = sender;
            this.messages = messages;
        }

        private String text() {
            return stripSectionColors(String.join("\n", this.messages));
        }
    }

    private CommandMap commandMap() {
        try {
            Object server = this.getServer();
            Object value = server.getClass().getMethod("getCommandMap").invoke(server);
            if (value instanceof CommandMap) {
                return (CommandMap)value;
            } else {
                throw new IllegalStateException("server CommandMap is not a Bukkit CommandMap: " + value);
            }
        } catch (ReflectiveOperationException reflective) {
            throw new IllegalStateException("cannot access server CommandMap", reflective);
        }
    }

    /**
     * 账本计划、票据防重放、幂等保留期与状态输出。
     */
    private String runTxProbe() {
        boolean capability = Octant.api().capabilities().has(Capability.TX);
        TicketService tickets = (TicketService)Octant.api().services().find(TicketService.class).orElse(null);
        Ledger ledger = (Ledger)Octant.api().services().find(Ledger.class).orElse(null);
        if (tickets == null) {
            return "passed=false, capability=" + capability + ", ticket=disabled, ledger=" + (ledger == null ? "disabled" : "present");
        } else {
            UUID holder = UUID.nameUUIDFromBytes("octant-tx-holder".getBytes(StandardCharsets.UTF_8));
            UUID stranger = UUID.nameUUIDFromBytes("octant-tx-stranger".getBytes(StandardCharsets.UTF_8));
            IdempotencyService idempotency = (IdempotencyService)Octant.api().services().find(IdempotencyService.class).orElse(null);
            Ticket ticket = tickets.issue(holder, "probe:tx", 60000L, Map.of("stage", "probe"));
            boolean peeked = tickets.peek(ticket.id()).isPresent();
            ConsumeResult wrong = tickets.consumeResult(ticket.id(), stranger);
            boolean wrongHolder = wrong.status() == ConsumeStatus.HOLDER_MISMATCH;
            ConsumeResult consumedResult = tickets.consumeResult(ticket.id(), holder);
            boolean consumed = consumedResult.status() == ConsumeStatus.OK;
            ConsumeResult replayResult = tickets.consumeResult(ticket.id(), holder);
            boolean replay = replayResult.status() == ConsumeStatus.CONSUMED;
            boolean unknownTicket = tickets.consumeResult("missing-ticket", holder).status() == ConsumeStatus.NOT_FOUND;
            Ticket shortLived = tickets.issue(holder, "probe:expire", 1L);

            try {
                Thread.sleep(5L);
            } catch (InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
            }

            boolean expired = tickets.consumeResult(shortLived.id(), holder).status() == ConsumeStatus.EXPIRED;
            Ticket revokeA = tickets.issue(holder, "probe:revoke", 60000L);
            Ticket revokeB = tickets.issue(holder, "probe:revoke", 60000L);
            Ticket revokeOther = tickets.issue(stranger, "probe:revoke", 60000L);
            Ticket revokeKeep = tickets.issue(holder, "probe:keep", 60000L);
            int revoked = tickets.revoke(holder, "probe:revoke");
            boolean revokeOk = revoked == 2
                && tickets.peek(revokeA.id()).isEmpty()
                && tickets.peek(revokeB.id()).isEmpty()
                && tickets.peek(revokeKeep.id()).isPresent()
                && tickets.peek(revokeOther.id()).isPresent();
            boolean revokeOtherOk = tickets.revoke("probe:revoke") == 1 && tickets.peek(revokeOther.id()).isEmpty();
            boolean idem = false;
            boolean purge = false;
            if (idempotency != null) {
                boolean first = idempotency.claim("probe:tx", "claim:probe", 60000L);
                boolean second = !idempotency.claim("probe:tx", "claim:probe", 60000L);
                idempotency.markDone("probe:tx", "claim:probe");
                boolean done = idempotency.find("probe:tx", "claim:probe").map(claim -> claim.state() == ClaimState.DONE).orElse(false);
                boolean afterDone = !idempotency.claim("probe:tx", "claim:probe", 60000L);
                idempotency.release("probe:tx", "claim:probe");
                boolean released = idempotency.find("probe:tx", "claim:probe").isEmpty();
                idempotency.purge("probe:purge", 0L);
                idempotency.claim("probe:purge", "done", 60000L);
                idempotency.markDone("probe:purge", "done");
                boolean retained = idempotency.purge("probe:purge", 60000L) == 0 && idempotency.find("probe:purge", "done").isPresent();
                boolean purged = idempotency.purge("probe:purge", 0L) == 1 && idempotency.find("probe:purge", "done").isEmpty();
                idempotency.claim("probe:purge", "expired", 1L);

                try {
                    Thread.sleep(5L);
                } catch (InterruptedException interruptedException2) {
                    Thread.currentThread().interrupt();
                }

                boolean expiredPurged = idempotency.purge("probe:purge", 60000L) == 1 && idempotency.find("probe:purge", "expired").isEmpty();
                purge = retained && purged && expiredPurged;
                idem = first && second && done && afterDone && released;
            }

            LedgerRequest request = LedgerRequest.of(
                holder, "probe:plan", new ResourceLine[]{ResourceLine.item(ItemRef.parse("minecraft:diamond", 10)), ResourceLine.coins(100.0)}
            );
            SettlementPlan plan = SettlementPlan.ratio(request, 0.2);
            ResourceLine kept = ((ResourceLine)request.resources().get(0)).scaled(plan.keepRatio(0));
            ResourceLine released = ((ResourceLine)request.resources().get(0)).scaled(1.0 - plan.keepRatio(0));
            boolean planOk = plan.size() == 2 && kept != null && kept.item().amount() == 2 && released != null && released.item().amount() == 8;
            String memoryLedger = this.memoryLedgerProbe(holder);
            boolean memoryOk = memoryLedger.startsWith("ok");
            String journalStore = this.journalStoreProbe(holder);
            boolean journalOk = "sync=true, async=true".equals(journalStore);
            String ledgerResult;
            if (ledger == null) {
                ledgerResult = "disabled";
            } else {
                try {
                    ledger.begin(request);
                    ledgerResult = "unexpected-begin";
                } catch (TxException txException) {
                    ledgerResult = "reject:" + txException.reason();
                }
            }

            boolean ledgerOk = ledger == null || "reject:OFFLINE".equals(ledgerResult);
            TxStatusService statusService = (TxStatusService)Octant.api().services().find(TxStatusService.class).orElse(null);
            String statusText = "disabled";
            boolean statusOk = false;
            if (statusService != null) {
                TxStatus status = statusService.status();
                statusText = "begin="
                    + status.begins()
                    + " settle="
                    + status.settles()
                    + " commit="
                    + status.commits()
                    + " rollback="
                    + status.rollbacks()
                    + " fail="
                    + status.failures()
                    + " open="
                    + status.openHandles()
                    + " tickets="
                    + status.tickets()
                    + " idem="
                    + status.idempotencyClaims()
                    + " recovery="
                    + status.recovery();
                statusOk = status.ledgerPresent() == (ledger != null)
                    && status.tickets() == tickets.size()
                    && status.idempotencyClaims() == (idempotency == null ? 0 : idempotency.size())
                    && status.openHandles() == (ledger == null ? 0 : ledger.openCount())
                    && (ledger == null || status.failures() >= 1L)
                    && ("automatic".equals(status.recovery()) || "business".equals(status.recovery()));
            }

            boolean passed = capability
                && peeked
                && wrongHolder
                && consumed
                && replay
                && unknownTicket
                && expired
                && revokeOk
                && revokeOtherOk
                && idem
                && (idempotency == null || purge)
                && planOk
                && ledgerOk
                && memoryOk
                && statusOk
                && journalOk;
            return "passed="
                + passed
                + ", capability="
                + capability
                + ", ticket="
                + ticket.id().substring(0, 8)
                + ", peek="
                + peeked
                + ", wrong-holder="
                + wrongHolder
                + ", consume="
                + consumed
                + ", replay="
                + replay
                + ", unknown="
                + unknownTicket
                + ", expired="
                + expired
                + ", revoke="
                + revoked
                + ", revoke-other="
                + revokeOtherOk
                + ", idem="
                + idem
                + ", idem-purge="
                + purge
                + ", open="
                + tickets.size()
                + ", plan="
                + planOk
                + ", kept="
                + (kept == null ? 0 : kept.item().amount())
                + ", released="
                + (released == null ? 0 : released.item().amount())
                + ", memory="
                + memoryLedger
                + ", journal-store="
                + journalStore
                + ", statusOk="
                + statusOk
                + ", status=["
                + statusText
                + "], ledger="
                + ledgerResult;
        }
    }

    /**
     * 在线玩家的账本快照落盘与 rollback 清理。
     */
    private String runTxRealProbe(Player player) {
        Ledger ledger = (Ledger)Octant.api().services().find(Ledger.class).orElse(null);
        if (ledger == null) {
            return "passed=false, reason=ledger-disabled";
        } else {
            ItemStack[] original = snapshotPlayerInventory(player);
            int totalExperience = player.getTotalExperience();
            int level = player.getLevel();
            float exp = player.getExp();
            LedgerHandle handle = null;
            boolean open = false;
            boolean journal = false;
            boolean rolledBack = false;
            boolean cleaned = false;
            boolean pendingEmpty = false;
            String failure = "NONE";

            try {
                resetPlayer(player);
                player.getInventory().setItem(0, new ItemStack(Material.STONE, 1));
                LedgerRequest request = LedgerRequest.of(
                    player.getUniqueId(), "probe:tx-real:" + UUID.randomUUID(), new ResourceLine[]{ResourceLine.item(ItemRef.parse("minecraft:stone", 1))}
                );
                handle = ledger.begin(request);
                open = handle.state() == LedgerState.OPEN && countMaterial(player, Material.STONE) == 0;
                Path file = this.journalFile(handle.id());
                journal = waitForPath(file, true, 2000L);
                if (journal) {
                    try {
                        String text = Files.readString(file, StandardCharsets.UTF_8);
                        journal = text.contains("handle: " + handle.id()) && text.contains("business-key: " + request.businessKey());
                    } catch (IOException io) {
                        journal = false;
                        failure = "IO:" + io.getMessage();
                    }
                }

                handle.rollback();
                rolledBack = handle.state() == LedgerState.ROLLED_BACK && countMaterial(player, Material.STONE) == 1;
                cleaned = waitForPath(file, false, 2000L);
                pendingEmpty = ledger.pending(player.getUniqueId()).isEmpty();
            } catch (RuntimeException runtime) {
                failure = runtime.getClass().getSimpleName() + ":" + runtime.getMessage();
                if (handle != null) {
                    try {
                        if (handle.state() == LedgerState.OPEN || handle.state() == LedgerState.SETTLED) {
                            handle.rollback();
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            } finally {
                restorePlayer(player, original, totalExperience, level, exp);
            }

            boolean passed = open && journal && rolledBack && cleaned && pendingEmpty && "NONE".equals(failure);
            return "passed="
                + passed
                + ", open="
                + open
                + ", journal="
                + journal
                + ", rollback="
                + rolledBack
                + ", cleaned="
                + cleaned
                + ", pendingEmpty="
                + pendingEmpty
                + ", failure="
                + failure;
        }
    }

    private Path journalFile(UUID handleId) {
        Plugin octant = this.getServer().getPluginManager().getPlugin("Octant");
        File folder = octant == null ? new File(this.getDataFolder(), "../Octant") : octant.getDataFolder();
        return new File(folder, "tx/journal/" + handleId + ".yml").toPath();
    }

    private static boolean waitForPath(Path path, boolean expected, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;

        while (System.currentTimeMillis() <= deadline) {
            if (Files.exists(path) == expected) {
                return true;
            }

            try {
                Thread.sleep(25L);
            } catch (InterruptedException interruptedException3) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        return Files.exists(path) == expected;
    }

    /**
     * 内存账本的并发与失败重试路径。
     */
    private String memoryLedgerProbe(UUID holder) {
        try {
            Class<?> type = Class.forName("cc.wecraft.octant.internal.tx.MemoryLedger");
            Object raw = type.getDeclaredConstructor().newInstance();
            Ledger memory = (Ledger)raw;
            type.getMethod("seed", UUID.class, String.class, double.class).invoke(memory, holder, "item:minecraft:diamond", 10.0);
            type.getMethod("seed", UUID.class, String.class, double.class).invoke(memory, holder, "coin:default", 100.0);
            LedgerRequest request = LedgerRequest.of(
                holder, "probe:memory", new ResourceLine[]{ResourceLine.item(ItemRef.parse("minecraft:diamond", 10)), ResourceLine.coins(100.0)}
            );
            LedgerHandle handle = memory.begin(request);
            boolean snapshots = memory.find(handle.id()).isPresent()
                && memory.findByBusinessKey(holder, "probe:memory").isPresent()
                && memory.pending(holder).size() == 1;

            boolean duplicate;
            try {
                memory.begin(request);
                duplicate = false;
            } catch (TxException txException2) {
                duplicate = txException2.reason() == TxReason.DUPLICATE;
            }

            SettlementReceipt settled = handle.settle(SettlementPlan.ratio(request, 0.2));
            boolean receipt = settled.releasedLines().size() == 2
                && ((ResourceLine)settled.releasedLines().get(0)).item().amount() == 8
                && settled.refundedCoins().getOrDefault("default", -1.0) == 80.0;
            SettlementReceipt committed = handle.commit();
            boolean idempotent = handle.state() == LedgerState.COMMITTED && handle.commit() == committed;
            boolean terminalFind = memory.find(handle.id()).isEmpty();

            boolean rollbackBlocked;
            try {
                handle.rollback();
                rollbackBlocked = false;
            } catch (TxException txException3) {
                rollbackBlocked = txException3.reason() == TxReason.ILLEGAL_STATE;
            }

            LedgerRequest second = LedgerRequest.of(
                holder, "probe:memory:rollback", new ResourceLine[]{ResourceLine.item(ItemRef.parse("minecraft:diamond", 2)), ResourceLine.coins(20.0)}
            );
            LedgerHandle secondHandle = memory.begin(second);
            SettlementReceipt rolled = secondHandle.rollback();
            boolean rollbackReceipt = rolled.releasedLines().size() == 2 && rolled.refundedCoins().getOrDefault("default", -1.0) == 20.0;

            for (String key : List.of("minecraft:emerald", "minecraft:gold_ingot", "minecraft:iron_ingot")) {
                type.getMethod("seed", UUID.class, String.class, double.class).invoke(raw, holder, "item:" + key, 10.0);
            }

            LedgerRequest retryRequest = LedgerRequest.of(
                holder,
                "probe:memory:retry",
                new ResourceLine[]{
                    ResourceLine.item(ItemRef.parse("minecraft:emerald", 10)),
                    ResourceLine.item(ItemRef.parse("minecraft:gold_ingot", 10)),
                    ResourceLine.item(ItemRef.parse("minecraft:iron_ingot", 10))
                }
            );
            LedgerHandle retryHandle = memory.begin(retryRequest);
            retryHandle.settle(SettlementPlan.ratio(retryRequest, 0.2));
            type.getMethod("failReleaseOnceAt", int.class).invoke(raw, 1);

            boolean releaseFailed;
            try {
                retryHandle.commit();
                releaseFailed = false;
            } catch (TxException txException4) {
                releaseFailed = txException4.reason() == TxReason.RELEASE_FAILED;
            }

            double balanceAfterFailure = (Double)type.getMethod("balance", UUID.class, String.class).invoke(raw, holder, "item:minecraft:emerald");
            SettlementReceipt retried = retryHandle.commit();
            double firstBalance = (Double)type.getMethod("balance", UUID.class, String.class).invoke(raw, holder, "item:minecraft:emerald");
            double secondBalance = (Double)type.getMethod("balance", UUID.class, String.class).invoke(raw, holder, "item:minecraft:gold_ingot");
            double thirdBalance = (Double)type.getMethod("balance", UUID.class, String.class).invoke(raw, holder, "item:minecraft:iron_ingot");
            boolean retryOk = releaseFailed
                && balanceAfterFailure == 8.0
                && firstBalance == 8.0
                && secondBalance == 8.0
                && thirdBalance == 8.0
                && retryHandle.state() == LedgerState.COMMITTED
                && retried.releasedLines().size() == 3
                && retried.releasedLines().stream().mapToInt(line -> line.item().amount()).sum() == 24;
            return snapshots && duplicate && receipt && idempotent && terminalFind && rollbackBlocked && rollbackReceipt && retryOk
                ? "ok, retry=" + retryOk
                : "state=false, retry=" + retryOk;
        } catch (Throwable throwable) {
            return "error=" + throwable.getClass().getSimpleName();
        }
    }

    /**
     * 文件账本的落盘、读回与清理。
     */
    private String journalStoreProbe(UUID holder) {
        Path root = new File(this.getDataFolder(), "tx-journal-probe").toPath();

        String constructor;
        try {
            Class<?> type = Class.forName("cc.wecraft.octant.internal.tx.LedgerStore");
            Constructor<?> constructorx = type.getConstructor(Path.class, Logger.class, boolean.class);
            LedgerRequest request = LedgerRequest.of(holder, "probe:journal", new ResourceLine[]{ResourceLine.item(ItemRef.parse("minecraft:stone", 1))});
            ItemStack[] inventory = new ItemStack[41];
            inventory[0] = new ItemStack(Material.STONE, 3);
            UUID handle = UUID.nameUUIDFromBytes("octant-tx-journal-handle".getBytes(StandardCharsets.UTF_8));
            boolean sync = this.journalStoreRoundTrip(type, constructorx, root.resolve("sync"), false, handle, request, inventory);
            boolean async = this.journalStoreRoundTrip(type, constructorx, root.resolve("async"), true, handle, request, inventory);
            return "sync=" + sync + ", async=" + async;
        } catch (Throwable throwable2) {
            constructor = "error=" + throwable2.getClass().getSimpleName();
        } finally {
            deleteTree(root);
        }

        return constructor;
    }

    private boolean journalStoreRoundTrip(
        Class<?> type, Constructor<?> constructor, Path directory, boolean async, UUID handle, LedgerRequest request, ItemStack[] inventory
    ) {
        deleteTree(directory);
        Object store = null;

        boolean failure;
        try {
            store = constructor.newInstance(directory, this.getLogger(), async);
            type.getMethod("write", UUID.class, LedgerRequest.class, ItemStack[].class, int.class, int.class, float.class, List.class)
                .invoke(store, handle, request, inventory, 10, 7, 0.5F, List.of());
            Optional<?> first = (Optional<?>)type.getMethod("read", UUID.class).invoke(store, handle);
            if (!first.isEmpty()) {
                Object snapshot = first.get();
                boolean open = snapshot.getClass().getMethod("state").invoke(snapshot) == LedgerState.OPEN;
                ItemStack[] frozen = (ItemStack[])snapshot.getClass().getMethod("inventory").invoke(snapshot);
                int totalExperience = (Integer)snapshot.getClass().getMethod("totalExperience").invoke(snapshot);
                int level = (Integer)snapshot.getClass().getMethod("level").invoke(snapshot);
                float exp = (Float)snapshot.getClass().getMethod("exp").invoke(snapshot);
                List<?> resources = (List<?>)snapshot.getClass().getMethod("resources").invoke(snapshot);
                boolean content = frozen.length == 41
                    && frozen[0] != null
                    && frozen[0].getType() == Material.STONE
                    && frozen[0].getAmount() == 3
                    && totalExperience == 10
                    && level == 7
                    && exp == 0.5F
                    && resources.size() == 1;
                SettlementPlan plan = SettlementPlan.ratio(request, 0.2);
                type.getMethod("updateState", UUID.class, LedgerState.class, SettlementPlan.class).invoke(store, handle, LedgerState.SETTLED, plan);
                Optional<?> second = (Optional<?>)type.getMethod("read", UUID.class).invoke(store, handle);
                boolean settled = second.isPresent()
                    && second.get().getClass().getMethod("state").invoke(second.get()) == LedgerState.SETTLED
                    && second.get().getClass().getMethod("plan").invoke(second.get()) instanceof SettlementPlan storedPlan
                    && storedPlan.keepRatio(0) == 0.2;
                type.getMethod("markReleased", UUID.class, int.class).invoke(store, handle, 0);
                List<Integer> progress = (List<Integer>)type.getMethod("releaseProgress", UUID.class).invoke(store, handle);
                boolean released = progress.contains(0);
                type.getMethod("delete", UUID.class).invoke(store, handle);
                boolean deleted = ((Optional)type.getMethod("read", UUID.class).invoke(store, handle)).isEmpty();
                int size = (Integer)type.getMethod("size").invoke(store);
                boolean asyncFlag = (Boolean)type.getMethod("asynchronous").invoke(store) == async;
                return open && content && settled && released && deleted && size == 0 && asyncFlag;
            }

            failure = false;
        } catch (Throwable throwable3) {
            this.getLogger().warning("tx journal probe failed: " + throwable3);
            return false;
        } finally {
            if (store != null) {
                try {
                    type.getMethod("close").invoke(store);
                } catch (Throwable throwable3) {
                    this.getLogger().warning("tx journal probe close failed: " + throwable3);
                }
            }

            deleteTree(directory);
        }

        return failure;
    }

    /**
     * 读条会话保持与串行键。
     */
    private String runWorkHoldProbe() {
        WorkService works = (WorkService)Octant.api().services().find(WorkService.class).orElse(null);
        if (works == null) {
            return "Work hold: work=disabled";
        } else {
            UUID holder = UUID.nameUUIDFromBytes("octant-work-hold".getBytes(StandardCharsets.UTF_8));

            for (WorkSession leftover : works.active()) {
                try {
                    works.cancel(leftover.id(), "probe hold reset");
                } catch (WorkException workException) {
                }
            }

            WorkSpec spec = WorkSpec.of(holder, "probe:work-hold", 600).withSerialKey("probe:hold");
            WorkSession session = works.begin(spec);
            return "Work hold: id=" + session.id() + ", active=" + works.size() + ", duration=" + session.spec().durationTicks();
        }
    }

    /**
     * 重启后恢复的会话数量与清理。
     */
    private String runWorkRecoveredProbe() {
        WorkRecoveryService recovery = (WorkRecoveryService)Octant.api().services().find(WorkRecoveryService.class).orElse(null);
        WorkService works = (WorkService)Octant.api().services().find(WorkService.class).orElse(null);
        if (recovery != null && works != null) {
            List<WorkSession> recovered = recovery.recovered();
            int count = recovery.recoveredCount();
            boolean listed = recovered.size() == count;
            boolean running = recovered.stream().allMatch(WorkSession::running);
            String ids = recovered.stream().map(sessionx -> sessionx.id().toString()).reduce((left, right) -> left + "," + right).orElse("-");
            int cancelled = 0;

            for (WorkSession session : recovered) {
                try {
                    works.cancel(session.id(), "probe recovered cleanup");
                    cancelled++;
                } catch (WorkException workException2) {
                }
            }

            boolean cleaned = recovery.recoveredCount() == 0;
            return "Work recovered: passed="
                + (listed && running && cancelled == count && cleaned)
                + ", count="
                + count
                + ", listed="
                + listed
                + ", running="
                + running
                + ", cancelled="
                + cancelled
                + ", cleaned="
                + cleaned
                + ", ids="
                + ids;
        } else {
            return "Work recovered: passed=false, recovery=missing";
        }
    }

    /**
     * work 读条进度、取消与终态事件。
     */
    private String runWorkProbe() {
        boolean capability = Octant.api().capabilities().has(Capability.WORK);
        boolean recoveryCapability = Octant.api().capabilities().has(Capability.WORK_RECOVERY);
        WorkService works = (WorkService)Octant.api().services().find(WorkService.class).orElse(null);
        if (works == null) {
            return "Work probe: passed=false, capability=" + capability + ", work=disabled";
        } else {
            WorkRecoveryService recovery = (WorkRecoveryService)Octant.api().services().find(WorkRecoveryService.class).orElse(null);
            int recoveredBeforeReset = recovery == null ? -1 : recovery.recoveredCount();

            for (WorkSession leftover : works.active()) {
                if (!"probe:work-hold".equals(leftover.spec().businessKey())) {
                    try {
                        works.cancel(leftover.id(), "probe reset");
                    } catch (WorkException workException3) {
                    }
                }
            }

            int baselineActive = works.size();
            UUID holder = UUID.nameUUIDFromBytes("octant-work-holder".getBytes(StandardCharsets.UTF_8));
            final int[] started = new int[]{0};
            final int[] finished = new int[]{0};
            Listener listener = new Listener() {
                @EventHandler
                public void onStarted(WorkSessionStartedEvent event) {
                    started[0]++;
                }

                @EventHandler
                public void onFinished(WorkSessionFinishedEvent event) {
                    finished[0]++;
                }
            };
            this.getServer().getPluginManager().registerEvents(listener, this);
            WorkSession running = works.begin(WorkSpec.of(holder, "probe:work", 1));
            boolean begun = running.running() && works.size() == baselineActive + 1;
            WorkSpec serialSpec = WorkSpec.of(holder, "probe:serial", 5).withSerialKey("probe:station");
            WorkSession serial = works.begin(serialSpec);

            boolean busy;
            try {
                works.begin(serialSpec);
                busy = false;
            } catch (WorkException workException4) {
                busy = workException4.reason() == WorkReason.BUSY;
            }

            WorkSession cancelled = works.cancel(serial.id(), "probe cancel");
            boolean cancelledOk = cancelled.state() == WorkState.CANCELLED && works.size() == baselineActive + 1;

            boolean cancelAgain;
            try {
                works.cancel(serial.id());
                cancelAgain = false;
            } catch (WorkException workException5) {
                cancelAgain = workException5.reason() == WorkReason.UNKNOWN_SESSION;
            }

            boolean busyOk = busy;
            boolean cancelAgainOk = cancelAgain;
            this.getServer()
                .getScheduler()
                .runTaskLater(
                    this,
                    () -> {
                        HandlerList.unregisterAll(listener);
                        boolean completed = finished[0] == 2 && started[0] == 2 && works.size() == baselineActive;
                        this.getLogger()
                            .info(
                                "Work probe: passed="
                                    + (capability && recoveryCapability && begun && busyOk && cancelledOk && cancelAgainOk && completed)
                                    + ", capability="
                                    + capability
                                    + ", recovery="
                                    + recoveryCapability
                                    + ", recovered-before-reset="
                                    + recoveredBeforeReset
                                    + ", baseline="
                                    + baselineActive
                                    + ", begun="
                                    + begun
                                    + ", busy="
                                    + busyOk
                                    + ", cancelled="
                                    + cancelledOk
                                    + ", cancel-again="
                                    + cancelAgainOk
                                    + ", started="
                                    + started[0]
                                    + ", finished="
                                    + finished[0]
                                    + ", active="
                                    + works.size()
                            );
                    },
                    4L
                );
            return "Work probe scheduled: capability="
                + capability
                + ", recovery="
                + recoveryCapability
                + ", recovered-before-reset="
                + recoveredBeforeReset
                + ", begun="
                + begun
                + ", busy="
                + busy
                + ", cancelled="
                + cancelledOk
                + ", cancel-again="
                + cancelAgain;
        }
    }

    /**
     * display 模块的实体文本与插值能力探测。
     */
    private String runDisplayProbe() {
        boolean capability = Octant.api().capabilities().has(Capability.DISPLAY);
        DisplayService displays = (DisplayService)Octant.api().services().find(DisplayService.class).orElse(null);
        if (displays == null) {
            return "Display probe: passed=false, capability=" + capability + ", display=disabled";
        } else {
            World world = (World)this.getServer().getWorlds().get(0);
            Location base = world.getSpawnLocation().add(0.5, 4.0, 0.5);
            DisplayHandle text = displays.text(TextDisplaySpec.of(base, "Octant <yellow>display</yellow>"));
            Location itemLocation = base.clone().add(1.0, 0.0, 0.0);
            DisplayHandle item = displays.item(ItemDisplaySpec.of(itemLocation, new ItemStack(Material.STONE)));
            this.getServer()
                .getScheduler()
                .runTaskLater(
                    this,
                    () -> {
                        boolean textOk = text.alive() && displays.size() == 2 && hasEntity(world, base, TextDisplay.class);
                        boolean itemOk = item.alive() && displays.size() == 2 && hasEntity(world, itemLocation, ItemDisplay.class);
                        boolean removed = displays.remove(text.id()) && displays.size() == 1;
                        boolean removeAgain = !displays.remove(text.id());
                        DisplayHandle shortLived = displays.text(TextDisplaySpec.of(base.clone().add(0.0, 1.0, 0.0), "temp").withDurationTicks(5));
                        this.getServer()
                            .getScheduler()
                            .runTaskLater(
                                this,
                                () -> {
                                    boolean expired = !shortLived.alive() && displays.size() == 1;
                                    int cleaned = displays.removeAll();
                                    this.getLogger()
                                        .info(
                                            "Display probe: passed="
                                                + (capability && textOk && itemOk && removed && removeAgain && expired && cleaned == 1)
                                                + ", capability="
                                                + capability
                                                + ", text="
                                                + textOk
                                                + ", item="
                                                + itemOk
                                                + ", removed="
                                                + removed
                                                + ", remove-again="
                                                + removeAgain
                                                + ", expired="
                                                + expired
                                                + ", cleaned="
                                                + cleaned
                                                + ", active="
                                                + displays.size()
                                        );
                                },
                                10L
                            );
                    },
                    1L
                );
            return "Display probe scheduled: capability=" + capability;
        }
    }

    private static boolean hasEntity(World world, Location center, Class<? extends Entity> type) {
        for (Entity entity : world.getNearbyEntities(center, 2.0, 2.0, 2.0)) {
            if (type.isInstance(entity)) {
                return true;
            }
        }

        return false;
    }

    public void onDisable() {
        if (this.perfProbe != null) {
            this.perfProbe.shutdown();
            this.perfProbe = null;
        }
        if (this.utilProbeEntity != null) {
            this.utilProbeEntity.remove();
            this.utilProbeEntity = null;
        }

        if (this.probeCommand != null) {
            this.probeCommand.unregister();
            this.probeCommand = null;
        }
    }

    private static final class ProbeCraftListener implements Listener {
        private final List<CraftSessionStartedEvent> started = new ArrayList<>();
        private final List<CraftSessionFinishedEvent> events = new ArrayList<>();

        @EventHandler
        public void onStarted(CraftSessionStartedEvent event) {
            this.started.add(event);
        }

        @EventHandler
        public void onFinished(CraftSessionFinishedEvent event) {
            this.events.add(event);
        }
    }

    private static final class ProbeJournal implements CraftJournal {
        private final boolean failBegin;
        private final boolean failCommit;
        private int begins;
        private int commits;
        private int rollbacks;
        private int compensations;

        private ProbeJournal(boolean failBegin, boolean failCommit) {
            this.failBegin = failBegin;
            this.failCommit = failCommit;
        }

        public void begin() {
            this.begins++;
            if (this.failBegin) {
                throw new IllegalStateException("probe begin failure");
            }
        }

        public void commit() {
            this.commits++;
            if (this.failCommit) {
                throw new IllegalStateException("probe commit failure");
            }
        }

        public void rollback() {
            this.rollbacks++;
        }

        public void compensate() {
            this.compensations++;
        }
    }

    private static final class QualityProbeJournal implements CraftJournal {
        private final CraftQuote quote;
        private String quality = "";
        private List<ItemRef> results = List.of();
        private int commits;
        private int commitsWithoutQuality;
        private int rollbacks;
        private int compensations;

        private QualityProbeJournal(CraftQuote quote) {
            this.quote = quote;
        }

        public void begin() {
        }

        public void commit() {
            this.commitsWithoutQuality++;
        }

        public void commit(String quality) {
            this.commits++;
            this.quality = quality == null ? "" : quality;
            this.results = this.quote.resultsFor(this.quality);
        }

        public void rollback() {
            this.rollbacks++;
        }

        public void compensate() {
            this.compensations++;
        }
    }
}
