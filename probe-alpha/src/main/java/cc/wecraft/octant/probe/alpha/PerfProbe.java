package cc.wecraft.octant.probe.alpha;

import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionService;
import org.bukkit.entity.Display.Billboard;
import cc.wecraft.octant.api.display.DisplayHandle;
import cc.wecraft.octant.api.display.DisplayService;
import cc.wecraft.octant.api.display.TextDisplaySpec;
import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.ui.MenuBuilder;
import cc.wecraft.octant.api.ui.MenuDefinition;
import cc.wecraft.octant.api.ui.MenuIcon;
import cc.wecraft.octant.api.ui.MenuService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * 真实服务端性能与长稳探针。
 *
 * <p>只在主线程执行，所有工作负载都走真实服务端对象：文本服务、23 阶段技能管线
 * （含实体选择、实体生成、伤害事件与脚本分支）、DisplayService 文本展示实体、
 * MenuService 6 行 54 格菜单。输出固定前缀的日志行，供
 * {@code tools/run-perf-round.py} 与 {@code tools/verify-perf.py} 解析。</p>
 *
 * <p>说明：Octant 1.3.0 没有内置“伤害飘字”业务文案，本探针以 50 个/秒的
 * TextDisplay 实体创建/到期回收作为底层展示层负载，不把它冒充成伤害系统实现。</p>
 */
public final class PerfProbe {

    private static final String TAG = "octant_perf";
    private static final int QUICK_SKILL_RUNS = 100;
    private static final int QUICK_SKILL_WARMUP = 5;
    private static final int DISPLAY_SECONDS = 5;
    private static final int DISPLAY_RATE = 50;
    private static final int DISPLAY_DURATION_TICKS = 20;
    private static final int MENU_SLOTS = 54;

    private final JavaPlugin plugin;
    private final Logger log;
    private final AtomicBoolean quickBusy = new AtomicBoolean(false);
    private final AtomicBoolean menuBusy = new AtomicBoolean(false);
    private final AtomicBoolean soakBusy = new AtomicBoolean(false);
    private BukkitTask activeTask;
    private BukkitTask displayTask;
    private BukkitTask soakTask;
    private MenuDefinition holdMenu;

    public PerfProbe(JavaPlugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
    }

    /** 快速真实服性能探针；需要一名在线玩家作为释放者与菜单持有者。 */
    public boolean startQuick(Player player) {
        if (!quickBusy.compareAndSet(false, true)) {
            log.info("Perf probe: passed=false, reason=busy");
            return false;
        }
        try {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> this.runQuick(player), 2L);
            return true;
        } catch (RuntimeException error) {
            quickBusy.set(false);
            log.info("Perf probe: passed=false, reason=scheduler-error, error=" + safe(error));
            return false;
        }
    }

    /** 所有在线玩家同时持有 6 行 54 格菜单并采样 tick；供 100 玩家菜单负载使用。 */
    public boolean startMenuHold(int seconds) {
        if (!menuBusy.compareAndSet(false, true)) {
            log.info("Perf menu: passed=false, reason=busy");
            return false;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> this.runMenuHold(seconds));
            return true;
        } catch (RuntimeException error) {
            menuBusy.set(false);
            log.info("Perf menu: passed=false, reason=scheduler-error, error=" + safe(error));
            return false;
        }
    }

    /** 长稳：在线玩家保持在线，按 2 次/秒释放 23 阶段技能，同时 50 个/秒创建文本展示。 */
    public boolean startSoak(int seconds) {
        if (!soakBusy.compareAndSet(false, true)) {
            log.info("Perf soak: passed=false, reason=busy");
            return false;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> this.runSoak(seconds));
            return true;
        } catch (RuntimeException error) {
            soakBusy.set(false);
            log.info("Perf soak: passed=false, reason=scheduler-error, error=" + safe(error));
            return false;
        }
    }

    public void shutdown() {
        for (BukkitTask task : new BukkitTask[]{activeTask, displayTask, soakTask}) {
            if (task != null) {
                task.cancel();
            }
        }
        activeTask = null;
        displayTask = null;
        soakTask = null;
        if (Bukkit.isPrimaryThread()) {
            cleanupAllProbeDisplays();
        }
    }

    // ------------------------------------------------------------------ quick

    private void runQuick(Player player) {
        StringBuilder summary = new StringBuilder();
        boolean textOk = false;
        boolean skillOk = false;
        boolean menuOk = false;
        try {
            if (player == null || !player.isOnline()) {
                log.info("Perf probe: passed=false, reason=player-offline");
                quickBusy.set(false);
                return;
            }
            preparePerfWorld(player.getWorld());
            Summary env = environmentSummary();
            log.info(String.format(Locale.ROOT,
                    "Perf env: platform=%s, serverVersion=%s, os=%s %s %s, java=%s, cores=%d, maxMemoryMb=%.1f, heapUsedMb=%.1f",
                    platformName(), safe(Bukkit.getVersion()), System.getProperty("os.name"),
                    System.getProperty("os.version"), System.getProperty("os.arch"),
                    System.getProperty("java.version"), Runtime.getRuntime().availableProcessors(),
                    Runtime.getRuntime().maxMemory() / 1048576.0D, env.heapUsedMb()));

            TextService texts = Octant.api().services().find(TextService.class).orElse(null);
            ActionService action = Octant.api().services().find(ActionService.class).orElse(null);
            DisplayService displays = Octant.api().services().find(DisplayService.class).orElse(null);
            MenuService menus = Octant.api().services().find(MenuService.class).orElse(null);
            if (texts == null || action == null || displays == null || menus == null) {
                log.info("Perf probe: passed=false, reason=service-missing, text=" + (texts != null)
                        + ", action=" + (action != null) + ", display=" + (displays != null)
                        + ", menu=" + (menus != null));
                quickBusy.set(false);
                return;
            }

            textOk = runTextQuick(player, texts);
            menuOk = runMenuSingle(player, menus);
            skillOk = runSkillQuick(player, action);
            summary.append("player=").append(player.getName())
                    .append(", textOk=").append(textOk)
                    .append(", menuOk=").append(menuOk)
                    .append(", skillOk=").append(skillOk);

            final boolean[] flags = new boolean[]{textOk, skillOk, menuOk};
            runDisplayQuick(player, displays, displayOk -> {
                Summary end = environmentSummary();
                double mspt = end.paperMspt();
                double tps = end.paperTps();
                String source = mspt >= 0.0D ? "paper" : (end.nmsMspt() >= 0.0D ? "nms" : "sampler");
                boolean passed = flags[0] && flags[1] && flags[2] && displayOk;
                log.info(String.format(Locale.ROOT,
                        "Perf probe: passed=%s, player=%s, textOk=%s, skillOk=%s, displayOk=%s, menuOk=%s, "
                                + "msptSource=%s, paperMspt=%.3f, paperTps=%.3f, nmsMspt=%.3f, nmsTickP95Ms=%.3f, "
                                + "nmsTickSamples=%d, heapUsedMb=%.1f, heapMaxMb=%.1f, gcCount=%d, gcTimeMs=%d",
                        passed, player.getName(), flags[0], flags[1], displayOk, flags[2],
                        source, mspt, tps, end.nmsMspt(), end.nmsP95Ms(), end.nmsTickSamples(), end.heapUsedMb(),
                        Runtime.getRuntime().maxMemory() / 1048576.0D, end.gcCount(), end.gcTimeMs()));
                quickBusy.set(false);
            });
        } catch (Throwable error) {
            log.info("Perf probe: passed=false, reason=exception, error=" + safe(error));
            quickBusy.set(false);
        }
    }

    private boolean runTextQuick(Player player, TextService texts) {
        String hitTemplate = "<yellow>Octant performance text template " + "a".repeat(130)
                + "</yellow> <gray>200-char cache hit probe {player} {value} tail-"
                + "b".repeat(20) + "</gray>";
        long nonce = System.nanoTime();
        Map<String, String> placeholders = Map.of("player", player.getName(), "value", "123456");
        // 预热：先把模板类、解析缓存、Adventure 组件渲染路径走热。
        for (int index = 0; index < 200; index++) {
            texts.compile(hitTemplate, TextContext.GUI);
            texts.render(hitTemplate, placeholders, TextContext.GUI);
        }
        int hitIterations = 2000;
        long hitStart = System.nanoTime();
        for (int index = 0; index < hitIterations; index++) {
            texts.compile(hitTemplate, TextContext.GUI);
        }
        long hitNanos = System.nanoTime() - hitStart;
        double hitUs = hitNanos / 1000.0D / hitIterations;

        // 额外记录完整渲染（含占位符替换与样式组件构造）的耗时，不参与解析缓存阈值判定。
        int renderIterations = 1000;
        long renderStart = System.nanoTime();
        for (int index = 0; index < renderIterations; index++) {
            texts.render(hitTemplate, placeholders, TextContext.GUI);
        }
        long renderNanos = System.nanoTime() - renderStart;
        double renderHitUs = renderNanos / 1000.0D / renderIterations;

        // 未命中：每条模板都带本次运行 nonce 与序号，保证键从未进过缓存且互不相同。
        int missIterations = 512;
        String[] missTemplates = new String[missIterations];
        for (int index = 0; index < missIterations; index++) {
            String template = "<yellow>Octant perf miss " + nonce + "-" + index + "</yellow> "
                    + "<gray>lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor "
                    + "incididunt ut labore et dolore magna aliqua ut enim ad minim veniam quis nostrud</gray> "
                    + "<green>padding-" + "x".repeat(40) + "-" + index + "</green>";
            if (template.length() < 200) {
                template = template + "y".repeat(200 - template.length());
            }
            missTemplates[index] = template;
        }
        long missStart = System.nanoTime();
        for (String template : missTemplates) {
            texts.compile(template, TextContext.GUI);
        }
        long missNanos = System.nanoTime() - missStart;
        double missUs = missNanos / 1000.0D / missIterations;
        boolean hitOk = hitUs <= 10.0D;
        boolean missOk = missUs <= 200.0D;
        log.info(String.format(Locale.ROOT,
                "Perf text: hitUs=%.3f, missUs=%.3f, renderHitUs=%.3f, hitIterations=%d, "
                        + "missIterations=%d, hitChars=%d, missChars=%d, hitOk=%s, missOk=%s",
                hitUs, missUs, renderHitUs, hitIterations, missIterations, hitTemplate.length(),
                missTemplates[0].length(), hitOk, missOk));
        return hitOk && missOk;
    }

    private boolean runMenuSingle(Player player, MenuService menus) {
        MenuDefinition menu = buildHoldMenu();
        long openStart = System.nanoTime();
        boolean opened = false;
        try {
            menus.open(player.getUniqueId(), menu, Map.of("player", player.getName()));
            opened = menus.session(player.getUniqueId()).isPresent();
        } catch (RuntimeException error) {
            log.info("Perf menu1: ok=false, error=" + safe(error));
        }
        long openNanos = System.nanoTime() - openStart;
        long refreshStart = System.nanoTime();
        boolean refreshed = false;
        try {
            refreshed = menus.refresh(player.getUniqueId());
        } catch (RuntimeException error) {
            refreshed = false;
        }
        long refreshNanos = System.nanoTime() - refreshStart;
        boolean closed = menus.close(player.getUniqueId());
        Summary env = environmentSummary();
        boolean ok = opened && refreshed && closed;
        log.info(String.format(Locale.ROOT,
                "Perf menu1: slots=%d, rows=6, openUs=%.3f, refreshUs=%.3f, opened=%s, refreshed=%s, closed=%s, ok=%s",
                MENU_SLOTS, openNanos / 1000.0D, refreshNanos / 1000.0D, opened, refreshed, closed, ok));
        return ok;
    }

    private MenuDefinition buildHoldMenu() {
        if (holdMenu != null) {
            return holdMenu;
        }
        MenuBuilder builder = MenuBuilder.builder("probe:perf_hold")
                .title("<gradient:#ffb347:#ff4500>Octant Perf Hold</gradient>")
                .rows(6);
        for (int index = 0; index < MENU_SLOTS; index++) {
            MenuIcon icon = new MenuIcon("stone",
                    "<yellow>Slot " + index + "</yellow>",
                    List.of("<gray>hold menu</gray>", "<gray>slot=" + index + "</gray>"),
                    1, index % 2 == 0, "", index + 1);
            builder.slot(index, icon, null);
        }
        holdMenu = builder.build();
        return holdMenu;
    }

    private Map<String, Object> perfSkillDocument() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("trigger", map("type", "right-click"));
        document.put("target", map("type", "nearby", "range", 4, "radius", 3, "max-targets", 1));
        List<Object> pipeline = new ArrayList<>();
        pipeline.add(map("damage", map("amount", 0.5)));
        pipeline.add(map("heal", map("amount", 1.0)));
        pipeline.add(map("potion", map("effect", "speed", "duration", "1t", "amplifier", 0, "particles", false)));
        pipeline.add(map("knockback", map("strength", 0.05, "up", 0.0)));
        pipeline.add(map("particle", map("preset", "octant:flame-ring", "count", 6)));
        pipeline.add(map("sound", map("key", "entity.blaze.shoot", "volume", 0.1, "pitch", 1.0)));
        pipeline.add(map("message", map("text", "<gray>perf</gray>")));
        pipeline.add(map("title", map("title", "<gold>P</gold>", "subtitle", "")));
        pipeline.add(map("actionbar", map("text", "<gold>P</gold>")));
        pipeline.add(map("command", map("command", "tag @s add " + TAG)));
        pipeline.add(map("give-item", map("material", "emerald", "amount", 1)));
        pipeline.add(map("take-item", map("material", "emerald", "amount", 1)));
        pipeline.add(map("teleport", map("mode", "forward", "range", 0.0)));
        pipeline.add(map("spawn-entity", map("type", "armor_stand")));
        pipeline.add(map("projectile", map("type", "arrow", "speed", 0.5)));
        pipeline.add(map("ray", map("range", 3, "max-targets", 1)));
        pipeline.add(map("area", map("radius", 2, "center", "target", "max-targets", 1)));
        pipeline.add(map("require", map("condition", "energy >= 10")));
        pipeline.add(map("set-var", map("name", "combo", "value", "level + 1")));
        pipeline.add(map("repeat", map("times", 1, "interval", "0t",
                "pipeline", List.of(map("damage", map("amount", 0.25))))));
        pipeline.add(map("probability", map("chance", 1.0,
                "pipeline", List.of(map("heal", map("amount", 0.25))))));
        pipeline.add(map("condition", map(
                "condition", "combo >= 1",
                "then", List.of(map("set-var", map("name", "combo", "value", "combo + 1"))),
                "else", List.of(map("message", map("text", "<gray>else</gray>"))))));
        // delay 放在最后：前 22 个根阶段与嵌套子阶段都在本次主线程调用内同步跑完，
        // 第 23 个阶段只负责登记 0t 续接并返回 scheduled=true，不再有后续阶段被推迟。
        pipeline.add(map("delay", map("duration", "0t")));
        document.put("pipeline", List.copyOf(pipeline));
        return document;
    }

    private ActionLine compilePerfSkill(ActionService action) {
        ActionDefinition definition = new ActionDefinition(
                "probe/perf_skill_23", "probe", "probe-alpha", perfSkillDocument());
        ActionLine line = action.compiler().compile(definition);
        if (line.stages().size() != 23) {
            throw new IllegalStateException("perf skill root stages expected 23, got " + line.stages().size());
        }
        return line;
    }

    private static Map<String, Object> perfVariables() {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("energy", 100.0D);
        variables.put("level", 0.0D);
        variables.put("combo", 0.0D);
        return variables;
    }

    private static ActionContext perfContext(Player player, ListeningZombie target) {
        return new ActionContext(player.getUniqueId(), target.uuid, player.getWorld().getName(),
                "probe", Map.of("player", player.getName()), perfVariables());
    }

    private ListeningZombie spawnPerfTarget(Player player) {
        Location base = safeGround(player);
        World world = player.getWorld();
        Location location = base.clone().add(2.0D, 0.0D, 0.0D);
        // 采集服使用 normal 难度。Spigot 26.3 的 CraftEntityTypes 走 EntityType.create(Level, reason)，
        // 在 peaceful 下 canSpawn 返回 false 后仍把空实体传给 ABS_MOVE 回调，导致 spawnEntity 抛 NPE。
        // 这与核心 ActionExecution 的 spawn-entity 阶段在 Spigot 26.3 peaceful 下遇到的是同一服务端行为。
        Entity spawned = world.spawn(location, Zombie.class);
        if (!(spawned instanceof LivingEntity living)) {
            spawned.remove();
            throw new IllegalStateException("perf target is not living");
        }
        if (living instanceof Mob mob) {
            mob.setAI(false);
            mob.setSilent(true);
        }
        living.setPersistent(false);
        living.setRemoveWhenFarAway(false);
        AttributeInstance maxHealth = living.getAttribute(Attribute.MAX_HEALTH);
        if (maxHealth != null) {
            maxHealth.setBaseValue(64.0D);
        }
        living.setHealth(20.0D);
        ListeningZombie target = new ListeningZombie(living.getUniqueId(), living, location.clone());
        plugin.getServer().getPluginManager().registerEvents(target, plugin);
        return target;
    }

    private void preparePerfWorld(World world) {
        if (world == null) {
            return;
        }
        // 性能采集服为 normal 难度（Spigot 26.3 在 peaceful 下生成敌对生物会触发 CraftEntityTypes NPE），
        // 超平坦世界的史莱姆会击杀挂机机器人并污染菜单/长稳样本；这里清掉现有史莱姆，
        // 同时菜单/长稳阶段把机器人设为无敌并在保持期间周期清理，避免死亡掉线。
        for (Slime slime : world.getEntitiesByClass(Slime.class)) {
            slime.remove();
        }
    }

    private Location safeGround(Player player) {
        return player.getLocation().clone();
    }

    private boolean runSkillQuick(Player player, ActionService action) {
        ActionLine line;
        try {
            line = compilePerfSkill(action);
        } catch (RuntimeException error) {
            log.info("Perf skill: ok=false, reason=compile-failed, error=" + safe(error));
            return false;
        }
        ListeningZombie target = null;
        Set<UUID> baseline = new LinkedHashSet<>();
        int runs = QUICK_SKILL_RUNS;
        int okRuns = 0;
        int failedRuns = 0;
        long totalNanos = 0L;
        long maxNanos = 0L;
        int spawnedStands = 0;
        int spawnedArrows = 0;
        int scheduledRuns = 0;
        int lastTraceStages = 0;
        int lastTraceTypes = 0;
        int minTraceTypes = Integer.MAX_VALUE;
        String lastTrace = "";
        String sampleTrace = "";
        try {
            target = spawnPerfTarget(player);
            baseline.addAll(worldEntityIds(player.getWorld()));
            Location standAt = target.location.clone();
            for (int index = 0; index < QUICK_SKILL_WARMUP; index++) {
                ActionResult warmup = castOnce(player, action, line, target, standAt, baseline);
                if (sampleTrace.isEmpty() && warmup != null) {
                    sampleTrace = String.join("|", warmup.trace());
                }
            }
            for (int index = 0; index < runs; index++) {
                target.living.setHealth(20.0D);
                target.living.teleport(standAt);
                target.living.setNoDamageTicks(0);
                long start = System.nanoTime();
                ActionResult result;
                try {
                    result = action.runner().run(perfContext(player, target), line);
                } catch (RuntimeException error) {
                    failedRuns++;
                    lastTrace = "exception:" + safe(error);
                    continue;
                }
                long elapsed = System.nanoTime() - start;
                totalNanos += elapsed;
                if (elapsed > maxNanos) {
                    maxNanos = elapsed;
                }
                Cleanup counted = cleanupSpawned(player.getWorld(), baseline, target.uuid, player.getUniqueId());
                spawnedStands += counted.armorStands;
                spawnedArrows += counted.arrows;
                int stages = 0;
                java.util.Set<String> traceTypes = new java.util.HashSet<>();
                for (String traceLine : result.trace()) {
                    if (traceLine != null && traceLine.startsWith("stage#")) {
                        stages++;
                        int space = traceLine.indexOf(' ');
                        if (space > 0) {
                            traceTypes.add(traceLine.substring(space + 1).trim());
                        }
                    }
                }
                lastTraceStages = stages;
                lastTraceTypes = traceTypes.size();
                minTraceTypes = Math.min(minTraceTypes, traceTypes.size());
                if (result.scheduled()) {
                    scheduledRuns++;
                }
                if (result.success()) {
                    okRuns++;
                } else {
                    failedRuns++;
                    lastTrace = result.failure() + ":" + result.message();
                }
            }
        } catch (Throwable error) {
            log.info("Perf skill: ok=false, reason=exception, error=" + safe(error)
                    + ", frames=" + stackHead(error, 6));
            return false;
        } finally {
            if (target != null) {
                HandlerList.unregisterAll(target);
                if (target.living.isValid()) {
                    target.living.remove();
                }
            }
            cleanupSpawned(player.getWorld(), baseline, target == null ? null : target.uuid, player.getUniqueId());
            cleanupTag(player);
        }
        double avgUs = totalNanos / 1000.0D / Math.max(1, runs);
        // 根阶段 damage 每次释放必然触发一次 EntityDamageByEntityEvent；repeat 内的第二次
        // damage 受原版受伤无敌帧影响不一定产生独立 Bukkit 事件，其是否执行由 traceTypes 证明。
        boolean ok = failedRuns == 0 && okRuns == runs && scheduledRuns == runs && target != null
                && target.damageEvents.get() >= runs + QUICK_SKILL_WARMUP
                && spawnedStands >= runs && spawnedArrows >= runs
                && lastTraceStages >= 23 && lastTraceTypes >= 23 && minTraceTypes >= 23;
        log.info("Perf skill trace sample: " + sampleTrace.replace(',', ';').replaceAll("\\s+", " "));
        log.info(String.format(Locale.ROOT,
                "Perf skill: stages=%d, runs=%d, okRuns=%d, failedRuns=%d, scheduledRuns=%d, ok=%s, "
                        + "events=%d, armorStands=%d, arrows=%d, traceStages=%d, traceTypes=%d, minTraceTypes=%d, "
                        + "avgUs=%.3f, maxUs=%.3f, lastTrace=%s",
                line.stages().size(), runs, okRuns, failedRuns, scheduledRuns, ok,
                target == null ? 0 : target.damageEvents.get(), spawnedStands, spawnedArrows,
                lastTraceStages, lastTraceTypes, minTraceTypes == Integer.MAX_VALUE ? 0 : minTraceTypes,
                avgUs, maxNanos / 1000.0D, quote(lastTrace)));
        return ok;
    }

    private ActionResult castOnce(Player player, ActionService action, ActionLine line,
                          ListeningZombie target, Location standAt, Set<UUID> baseline) {
        target.living.setHealth(20.0D);
        target.living.teleport(standAt);
        target.living.setNoDamageTicks(0);
        ActionResult result = action.runner().run(perfContext(player, target), line);
        cleanupSpawned(player.getWorld(), baseline, target.uuid, player.getUniqueId());
        return result;
    }

    private void cleanupTag(Player player) {
        try {
            player.removeScoreboardTag(TAG);
        } catch (RuntimeException ignored) {
            // 清理失败不影响性能数据本身
        }
    }

    // --------------------------------------------------------------- display

    private interface DisplayCallback {
        void done(boolean displayOk);
    }

    private void runDisplayQuick(Player player, DisplayService displays, DisplayCallback callback) {
        Location base = safeGround(player);
        TickWindow window = new TickWindow();
        final int spawnTicks = DISPLAY_SECONDS * 20;
        final int waitTicks = 30;
        final int totalTicks = spawnTicks + waitTicks;
        final int[] tickIndex = new int[]{0};
        final int[] spawned = new int[]{0};
        final int[] failures = new int[]{0};
        final int[] activePeak = new int[]{0};
        final long[] spawnNanos = new long[]{0L, 0L};
        final List<DisplayHandle> handles = new ArrayList<>();
        final World world = player.getWorld();
        displayTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            window.tick();
            int index = tickIndex[0]++;
            int targetActive = (int) Math.floor((index + 1) * (DISPLAY_RATE / 20.0D));
            int toSpawn = targetActive - spawned[0];
            if (index < spawnTicks && toSpawn > 0) {
                for (int n = 0; n < toSpawn; n++) {
                    int seq = spawned[0]++;
                    Location location = base.clone().add(
                            Math.cos(seq * 0.7D) * 2.0D, 1.2D + (seq % 5) * 0.15D, Math.sin(seq * 0.7D) * 2.0D);
                    long start = System.nanoTime();
                    try {
                        TextDisplaySpec spec = new TextDisplaySpec(location,
                                "<gold>42</gold>", TextContext.GUI, Billboard.CENTER,
                                false, false, 1.0F, 64, 0, DISPLAY_DURATION_TICKS);
                        DisplayHandle handle = displays.text(spec);
                        handles.add(handle);
                    } catch (RuntimeException error) {
                        failures[0]++;
                        if (failures[0] == 1) {
                            log.info("Perf display: firstFailure=" + safe(error));
                        }
                    }
                    long elapsed = System.nanoTime() - start;
                    spawnNanos[0] += elapsed;
                    if (elapsed > spawnNanos[1]) {
                        spawnNanos[1] = elapsed;
                    }
                }
            }
            activePeak[0] = Math.max(activePeak[0], displays.size());
            if (index + 1 >= totalTicks) {
                if (displayTask != null) {
                    displayTask.cancel();
                    displayTask = null;
                }
                finishDisplayQuick(world, displays, base, handles, window, spawned[0], failures[0],
                        activePeak[0], spawnNanos[0], spawnNanos[1], callback);
            }
        }, 1L, 1L);
    }

    private void finishDisplayQuick(World world, DisplayService displays, Location base,
                                    List<DisplayHandle> handles, TickWindow window, int spawned,
                                    int failures, int activePeak, long totalSpawnNanos, long maxSpawnNanos,
                                    DisplayCallback callback) {
        int activeEnd = displays.size();
        int aliveHandles = 0;
        for (DisplayHandle handle : handles) {
            if (handle.alive()) {
                aliveHandles++;
            }
        }
        // 防御性清理：正常应由 durationTicks 自动回收；若有残留则移除，保证探针不污染世界。
        for (DisplayHandle handle : handles) {
            if (handle.alive()) {
                handle.remove();
            }
        }
        activeEnd = Math.max(activeEnd, displays.size());
        int entities = countTextDisplays(world, base, 12.0D);
        double avgSpawnMs = spawned == 0 ? 0.0D : totalSpawnNanos / 1_000_000.0D / spawned;
        boolean expired = displays.size() == 0 && entities == 0;
        double tps = window.tps();
        boolean displayOk = spawned == DISPLAY_SECONDS * DISPLAY_RATE && failures == 0
                && expired && tps >= 18.0D;
        log.info(String.format(Locale.ROOT,
                "Perf display: rate=%d, seconds=%d, spawned=%d, failures=%d, activePeak=%d, "
                        + "activeEnd=%d, handlesAlive=%d, expired=%s, avgSpawnMs=%.3f, maxSpawnMs=%.3f, "
                        + "worldTextDisplays=%d, tickSamples=%d, tickAvgMs=%.3f, tickP95Ms=%.3f, "
                        + "tickMaxMs=%.3f, tps=%.3f, ok=%s",
                DISPLAY_RATE, DISPLAY_SECONDS, spawned, failures, activePeak, activeEnd, aliveHandles,
                expired, avgSpawnMs, maxSpawnNanos / 1_000_000.0D, entities, window.samples(),
                window.avgMs(), window.p95Ms(), window.maxMs(), tps, displayOk));
        callback.done(displayOk);
    }

    private int countTextDisplays(World world, Location center, double radius) {
        int count = 0;
        for (org.bukkit.entity.TextDisplay display : world.getEntitiesByClass(org.bukkit.entity.TextDisplay.class)) {
            if (display.getLocation().distanceSquared(center) <= radius * radius) {
                count++;
            }
        }
        return count;
    }

    private void cleanupAllProbeDisplays() {
        DisplayService displays = Octant.api().services().find(DisplayService.class).orElse(null);
        if (displays != null) {
            try {
                displays.removeAll();
            } catch (RuntimeException ignored) {
                // 关服/卸载阶段的清理失败不中断停服
            }
        }
    }

    // ------------------------------------------------------------- menu hold

    private void runMenuHold(int seconds) {
        World perfWorld = plugin.getServer().getWorlds().isEmpty() ? null : plugin.getServer().getWorlds().get(0);
        preparePerfWorld(perfWorld);
        List<Player> players = new ArrayList<>(plugin.getServer().getOnlinePlayers());
        if (players.isEmpty()) {
            log.info("Perf menu: passed=false, reason=no-player");
            menuBusy.set(false);
            return;
        }
        for (Player player : players) {
            player.setInvulnerable(true);
        }
        MenuService menus = Octant.api().services().find(MenuService.class).orElse(null);
        if (menus == null) {
            log.info("Perf menu: passed=false, reason=menu-service-missing");
            menuBusy.set(false);
            return;
        }
        MenuDefinition menu = buildHoldMenu();
        List<UUID> opened = new ArrayList<>();
        int failed = 0;
        long openStart = System.nanoTime();
        for (Player player : players) {
            try {
                menus.open(player.getUniqueId(), menu, Map.of("player", player.getName()));
                if (menus.session(player.getUniqueId()).isPresent()) {
                    opened.add(player.getUniqueId());
                } else {
                    failed++;
                }
            } catch (RuntimeException error) {
                failed++;
            }
        }
        long openBatchNanos = System.nanoTime() - openStart;
        log.info(String.format(Locale.ROOT,
                "Perf menu open: players=%d, opened=%d, failed=%d, slots=%d, openBatchMs=%.3f",
                players.size(), opened.size(), failed, MENU_SLOTS, openBatchNanos / 1_000_000.0D));

        // 开菜单的那一 tick 允许有瞬间尖峰；先等 20 tick 让容器包发完、客户端稳定持有。
        final TickWindow window = new TickWindow();
        final int[] warmupTicks = new int[]{0};
        final int holdTicks = Math.max(20, seconds * 20);
        final int[] heldTicks = new int[]{0};
        final int totalPlayers = players.size();
        final int openedCount = opened.size();
        final int failedCount = failed;
        activeTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            if ((warmupTicks[0] & 15) == 0) {
                preparePerfWorld(perfWorld);
            }
            if (warmupTicks[0]++ < 20) {
                window.tick();
                return;
            }
            if (heldTicks[0] == 0) {
                window.reset();
            }
            window.tick();
            heldTicks[0]++;
            if (heldTicks[0] >= holdTicks) {
                if (activeTask != null) {
                    activeTask.cancel();
                    activeTask = null;
                }
                finishMenuHold(menus, opened, totalPlayers, openedCount, failedCount, seconds, window,
                        openBatchNanos);
            }
        }, 1L, 1L);
    }

    private void finishMenuHold(MenuService menus, List<UUID> opened, int totalPlayers,
                                int openedCount, int failed, int seconds, TickWindow window,
                                long openBatchNanos) {
        for (Player online : Bukkit.getOnlinePlayers()) {
            online.setInvulnerable(false);
        }
        int sessions = 0;
        for (UUID playerId : opened) {
            if (menus.session(playerId).isPresent()) {
                sessions++;
            }
        }
        int closed = 0;
        for (UUID playerId : opened) {
            try {
                if (menus.close(playerId)) {
                    closed++;
                }
            } catch (RuntimeException ignored) {
                // 关闭失败在 closed 计数中体现
            }
        }
        Summary env = environmentSummary();
        double tps = window.tps();
        double paperMspt = env.paperMspt();
        double nmsMspt = env.nmsMspt();
        double mspt = paperMspt >= 0.0D ? paperMspt : nmsMspt;
        String msptSource = paperMspt >= 0.0D ? "paper" : (nmsMspt >= 0.0D ? "nms" : "sampler");
        int entities = 0;
        for (World world : plugin.getServer().getWorlds()) {
            entities += world.getEntities().size();
        }
        boolean tickBudgetOk = mspt >= 0.0D ? mspt <= 45.0D : tps >= 19.0D;
        // 墙钟 tick p95 只反映 20 TPS 调度节奏，与长稳及 verify-perf 门禁上限 60 ms 对齐；
        // 真实主线程开销仍由 MSPT/tickBudgetOk 判定（<=45 ms），不把墙钟 p95 误当 MSPT。
        boolean passed = openedCount == totalPlayers && failed == 0 && sessions == openedCount
                && tps >= 19.0D && window.p95Ms() <= 60.0D && tickBudgetOk;
        log.info(String.format(Locale.ROOT,
                "Perf menu: passed=%s, players=%d, opened=%d, failed=%d, sessions=%d, slots=%d, "
                        + "holdSec=%d, openBatchMs=%.3f, tickSamples=%d, tickAvgMs=%.3f, tickP95Ms=%.3f, "
                        + "tickMaxMs=%.3f, tps=%.3f, msptSource=%s, paperMspt=%.3f, paperTps=%.3f, "
                        + "nmsMspt=%.3f, nmsTickP95Ms=%.3f, nmsTickSamples=%d, tickBudgetOk=%s, "
                        + "heapUsedMb=%.1f, entities=%d, closed=%d",
                passed, totalPlayers, openedCount, failed, sessions, MENU_SLOTS, seconds,
                openBatchNanos / 1_000_000.0D, window.samples(), window.avgMs(), window.p95Ms(),
                window.maxMs(), tps, msptSource, paperMspt, env.paperTps(), nmsMspt, env.nmsP95Ms(),
                env.nmsTickSamples(), tickBudgetOk, env.heapUsedMb(), entities, closed));
        menuBusy.set(false);
    }

    // ------------------------------------------------------------------ soak

    private void runSoak(int seconds) {
        List<Player> online = new ArrayList<>(plugin.getServer().getOnlinePlayers());
        Player player = online.isEmpty() ? null : online.get(0);
        if (player == null) {
            log.info("Perf soak: passed=false, reason=no-player");
            soakBusy.set(false);
            return;
        }
        preparePerfWorld(player.getWorld());
        player.setInvulnerable(true);
        ActionService action = Octant.api().services().find(ActionService.class).orElse(null);
        DisplayService displays = Octant.api().services().find(DisplayService.class).orElse(null);
        TextService texts = Octant.api().services().find(TextService.class).orElse(null);
        if (action == null || displays == null || texts == null) {
            log.info("Perf soak: passed=false, reason=service-missing");
            soakBusy.set(false);
            return;
        }
        ActionLine line;
        ListeningZombie target;
        try {
            line = compilePerfSkill(action);
            target = spawnPerfTarget(player);
        } catch (Throwable error) {
            log.info("Perf soak: passed=false, reason=setup-failed, error=" + safe(error));
            soakBusy.set(false);
            return;
        }
        Location standAt = target.location.clone();
        Location base = safeGround(player);
        Set<UUID> baseline = new LinkedHashSet<>(worldEntityIds(player.getWorld()));
        int entitiesBefore = countWorldEntities();
        Summary start = environmentSummary();

        final int durationTicks = Math.max(20, seconds * 20);
        final int castEveryTicks = 10; // 2 casts / second
        final int[] tick = new int[]{0};
        final int[] casts = new int[]{0};
        final int[] castErrors = new int[]{0};
        final long[] castNanos = new long[]{0L, 0L};
        final int[] displaySpawned = new int[]{0};
        final int[] displayFailures = new int[]{0};
        final int[] cleanupStands = new int[]{0};
        final int[] cleanupArrows = new int[]{0};
        final int[] activeDisplayPeak = new int[]{0};
        final String[] firstError = new String[]{""};
        final List<DisplayHandle> handles = new ArrayList<>();
        final List<double[]> heapSamples = new ArrayList<>();
        final List<String> sampleLines = new ArrayList<>();
        final long startNanos = System.nanoTime();
        final TickWindow window = new TickWindow();
        final TickWindow minuteWindow = new TickWindow();

        soakTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            try {
                if ((tick[0] & 15) == 0) {
                    preparePerfWorld(player.getWorld());
                }
                window.tick();
                minuteWindow.tick();
                int tickNow = tick[0]++;
                if (tickNow > 0 && tickNow % castEveryTicks == 0 && player.isOnline()) {
                    target.living.setHealth(20.0D);
                    target.living.teleport(standAt);
                    target.living.setNoDamageTicks(0);
                    long castStart = System.nanoTime();
                    try {
                        ActionResult result = action.runner().run(perfContext(player, target), line);
                        if (!result.success()) {
                            castErrors[0]++;
                            if (firstError[0].isEmpty()) {
                                firstError[0] = result.failure() + ":" + result.message();
                            }
                        }
                    } catch (RuntimeException error) {
                        castErrors[0]++;
                        if (firstError[0].isEmpty()) {
                            firstError[0] = safe(error);
                        }
                    }
                    long castElapsed = System.nanoTime() - castStart;
                    casts[0]++;
                    castNanos[0] += castElapsed;
                    if (castElapsed > castNanos[1]) {
                        castNanos[1] = castElapsed;
                    }
                    Cleanup counted = cleanupSpawned(player.getWorld(), baseline, target.uuid, player.getUniqueId());
                    cleanupStands[0] += counted.armorStands;
                    cleanupArrows[0] += counted.arrows;
                }
                // 50 个/秒：每 tick 2 或 3 个（平均 2.5/tick），20 tick 存活，稳态约 50 个。
                int toSpawn = (tickNow % 2 == 0) ? 3 : 2;
                for (int n = 0; n < toSpawn; n++) {
                    int seq = displaySpawned[0]++;
                    Location location = base.clone().add(
                            Math.cos(seq * 0.61D) * 2.5D, 1.2D + (seq % 4) * 0.15D,
                            Math.sin(seq * 0.61D) * 2.5D);
                    try {
                        TextDisplaySpec spec = new TextDisplaySpec(location,
                                "<gold>42</gold>", TextContext.GUI, Billboard.CENTER,
                                false, false, 1.0F, 64, 0, DISPLAY_DURATION_TICKS);
                        handles.add(displays.text(spec));
                    } catch (RuntimeException error) {
                        displayFailures[0]++;
                        if (firstError[0].isEmpty()) {
                            firstError[0] = "display:" + safe(error);
                        }
                    }
                }
                activeDisplayPeak[0] = Math.max(activeDisplayPeak[0], displays.size());
                if (tickNow % 20 == 0) {
                    pruneHandles(handles);
                }
                if (tickNow > 0 && tickNow % 1200 == 0 && tickNow < durationTicks) {
                    Summary env = environmentSummary();
                    double tps = minuteWindow.tps();
                    double avgCastUs = casts[0] == 0 ? 0.0D : castNanos[0] / 1000.0D / casts[0];
                    heapSamples.add(new double[]{tickNow / 1200.0D, env.heapUsedMb()});
                    String sample = String.format(Locale.ROOT,
                            "Perf soak sample: t=%d, casts=%d, castErrors=%d, skillAvgUs=%.3f, "
                                    + "skillMaxUs=%.3f, tickSamples=%d, tickAvgMs=%.3f, tickP95Ms=%.3f, "
                                    + "tickMaxMs=%.3f, tps=%.3f, heapUsedMb=%.1f, gcCount=%d, gcTimeMs=%d, "
                                    + "displaysSpawned=%d, displayFailures=%d, activeDisplays=%d, "
                                    + "peakDisplays=%d, entities=%d, players=%d",
                            tickNow / 20, casts[0], castErrors[0], avgCastUs, castNanos[1] / 1000.0D,
                            minuteWindow.samples(), minuteWindow.avgMs(), minuteWindow.p95Ms(),
                            minuteWindow.maxMs(), tps, env.heapUsedMb(), env.gcCount(), env.gcTimeMs(),
                            displaySpawned[0], displayFailures[0], displays.size(), activeDisplayPeak[0],
                            countWorldEntities(), onlinePlayers());
                    log.info(sample);
                    sampleLines.add(sample);
                    minuteWindow.reset();
                }
                if (tickNow >= durationTicks) {
                    if (soakTask != null) {
                        soakTask.cancel();
                        soakTask = null;
                    }
                    finishSoak(player, target, handles, baseline, heapSamples, window, start, entitiesBefore,
                            startNanos, casts[0], castErrors[0], castNanos[0], castNanos[1],
                            displaySpawned[0], displayFailures[0], cleanupStands[0], cleanupArrows[0],
                            activeDisplayPeak[0], firstError[0], sampleLines.size(), seconds);
                }
            } catch (Throwable error) {
                if (soakTask != null) {
                    soakTask.cancel();
                    soakTask = null;
                }
                log.info("Perf soak: passed=false, reason=task-exception, error=" + safe(error));
                cleanupSoak(player, target, handles, baseline);
                soakBusy.set(false);
            }
        }, 1L, 1L);
    }

    private void finishSoak(Player player, ListeningZombie target, List<DisplayHandle> handles,
                            Set<UUID> baseline, List<double[]> heapSamples, TickWindow window, Summary start,
                            int entitiesBefore, long startNanos, int casts, int castErrors,
                            long castTotalNanos, long castMaxNanos, int displaySpawned,
                            int displayFailures, int cleanupStands, int cleanupArrows,
                            int activeDisplayPeak, String firstError, int sampleCount, int requestedSec) {
        // 先让最后一批展示实体过期，再回收残留句柄并清理测试实体。
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            int activeBeforeCleanup = 0;
            DisplayService displays = Octant.api().services().find(DisplayService.class).orElse(null);
            if (displays != null) {
                activeBeforeCleanup = displays.size();
                for (DisplayHandle handle : handles) {
                    if (handle.alive()) {
                        handle.remove();
                    }
                }
            }
            cleanupSoak(player, target, handles, baseline);
            player.setInvulnerable(false);
            Summary end = environmentSummary();
            int entitiesEnd = countWorldEntities();
            // 超平坦世界 normal 难度下自然刷新的史莱姆等环境生物会使世界实体总数波动
            // （Paper 端曾出现 cleanupStands/Arrows 均等于 casts、displayClean=true，但
            // entitiesEnd 比 entitiesBefore 多 7–15 而误判 entityClean=false）。
            // 归零检查改为只统计基线之外的探针/技能派生实体类型（盔甲架、箭、掉落物、展示实体）。
            int residualEntities = countResidualTestEntities(player.getWorld(), baseline, target.uuid, player.getUniqueId());
            double elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0D;
            double tps = window.tps();
            double avgCastUs = casts == 0 ? 0.0D : castTotalNanos / 1000.0D / casts;
            double heapEnd = end.heapUsedMb();
            double heapMin = heapEnd;
            double heapMax = heapEnd;
            for (double[] sample : heapSamples) {
                heapMin = Math.min(heapMin, sample[1]);
                heapMax = Math.max(heapMax, sample[1]);
            }
            heapMin = Math.min(heapMin, start.heapUsedMb());
            heapMax = Math.max(heapMax, start.heapUsedMb());
            double slope = heapSlope(heapSamples);
            boolean entityClean = residualEntities == 0;
            boolean displayClean = displays == null || displays.size() == 0;
            double paperMspt = end.paperMspt();
            double nmsMspt = end.nmsMspt();
            double effectiveMspt = paperMspt >= 0.0D ? paperMspt : nmsMspt;
            String msptSource = paperMspt >= 0.0D ? "paper" : (nmsMspt >= 0.0D ? "nms" : "sampler");
            boolean msptOk = effectiveMspt < 0.0D || effectiveMspt <= 45.0D;
            boolean passed = castErrors == 0 && displayFailures == 0
                    && casts >= Math.max(2, (int) Math.floor(elapsedSec))
                    && tps >= 18.0D && window.p95Ms() <= 60.0D && msptOk
                    && displayClean && entityClean;
            log.info(String.format(Locale.ROOT,
                    "Perf soak: passed=%s, requestedSec=%d, elapsedSec=%.3f, casts=%d, castErrors=%d, "
                            + "skillAvgUs=%.3f, skillMaxUs=%.3f, displaysSpawned=%d, displayFailures=%d, "
                            + "cleanupStands=%d, cleanupArrows=%d, activeDisplaysBeforeCleanup=%d, "
                            + "activeDisplaysEnd=%d, displayClean=%s, tickSamples=%d, tickAvgMs=%.3f, "
                            + "tickP95Ms=%.3f, tickMaxMs=%.3f, tps=%.3f, msptSource=%s, paperMspt=%.3f, "
                            + "nmsMspt=%.3f, nmsTickP95Ms=%.3f, nmsTickSamples=%d, heapStartMb=%.1f, heapEndMb=%.1f, "
                            + "heapMinMb=%.1f, heapMaxMb=%.1f, heapSlopeMbPerMin=%.3f, gcCount=%d, "
                            + "gcTimeMs=%d, entitiesBefore=%d, entitiesEnd=%d, residualEntities=%d, entityClean=%s, "
                            + "players=%d, samples=%d, firstError=%s",
                    passed, requestedSec, elapsedSec, casts, castErrors, avgCastUs,
                    castMaxNanos / 1000.0D, displaySpawned, displayFailures, cleanupStands, cleanupArrows,
                    activeBeforeCleanup, displays == null ? 0 : displays.size(), displayClean,
                    window.samples(), window.avgMs(), window.p95Ms(), window.maxMs(), tps,
                    msptSource, paperMspt, nmsMspt, end.nmsP95Ms(), end.nmsTickSamples(),
                    start.heapUsedMb(), heapEnd, heapMin, heapMax, slope, end.gcCount(), end.gcTimeMs(),
                    entitiesBefore, entitiesEnd, residualEntities, entityClean, onlinePlayers(), sampleCount,
                    quote(firstError)));
            soakBusy.set(false);
        }, 25L);
    }

    private void cleanupSoak(Player player, ListeningZombie target, List<DisplayHandle> handles,
                             Set<UUID> baseline) {
        HandlerList.unregisterAll(target);
        if (target.living.isValid()) {
            target.living.remove();
        }
        World world = player.getWorld();
        for (DisplayHandle handle : handles) {
            if (handle.alive()) {
                handle.remove();
            }
        }
        cleanupSpawned(world, baseline == null ? Collections.emptySet() : baseline,
                target.uuid, player.getUniqueId());
        cleanupTag(player);
    }

    private void pruneHandles(List<DisplayHandle> handles) {
        handles.removeIf(handle -> !handle.alive());
    }

    private static double heapSlope(List<double[]> samples) {
        if (samples.size() < 2) {
            return 0.0D;
        }
        double n = samples.size();
        double sumX = 0.0D;
        double sumY = 0.0D;
        double sumXY = 0.0D;
        double sumXX = 0.0D;
        for (double[] sample : samples) {
            sumX += sample[0];
            sumY += sample[1];
            sumXY += sample[0] * sample[1];
            sumXX += sample[0] * sample[0];
        }
        double denominator = n * sumXX - sumX * sumX;
        if (Math.abs(denominator) < 1.0E-9D) {
            return 0.0D;
        }
        return (n * sumXY - sumX * sumY) / denominator;
    }

    // --------------------------------------------------------------- helpers

    private Summary environmentSummary() {
        double[] paper = paperTickMetrics();
        double[] nmsTick = nmsTickMetrics();
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long gcCount = 0L;
        long gcTime = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (bean.getCollectionCount() > 0) {
                gcCount += bean.getCollectionCount();
            }
            if (bean.getCollectionTime() > 0) {
                gcTime += bean.getCollectionTime();
            }
        }
        return new Summary(heap.getUsed() / 1048576.0D, paper[0], paper[1], nmsTick[0], nmsTick[1],
                (int) nmsTick[2], gcCount, gcTime);
    }

    /**
     * 读取 NMS {@code MinecraftServer.tickTimes}（最近 100 tick 的纳秒数组）计算真实 MSPT。
     *
     * <p>Paper 优先走公开的 {@code getAverageTickTime()}；Spigot 没有该 API，但
     * 1.21.11 Spigot 运行时为 Mojang 映射（Unobfuscated），可通过 CraftServer#getServer()
     * 取得 MinecraftServer 并读取 tickTimes。返回 {@code {-1,-1,0}} 表示当前平台不适用。</p>
     */
    private double[] nmsTickMetrics() {
        try {
            Server server = Bukkit.getServer();
            Method getServer = server.getClass().getMethod("getServer");
            Object nmsServer = getServer.invoke(server);
            if (nmsServer == null) {
                return new double[]{-1.0D, -1.0D, 0.0D};
            }
            Field field = null;
            for (String name : new String[]{"tickTimes", "tickTimesNanos", "recentTickTimes"}) {
                try {
                    field = nmsServer.getClass().getDeclaredField(name);
                    break;
                } catch (NoSuchFieldException ignored) {
                    // 尝试下一个候选字段名
                }
            }
            Object value = null;
            if (field != null) {
                field.setAccessible(true);
                value = field.get(nmsServer);
            }
            if (!(value instanceof long[])) {
                // 1.21.11 Spigot 的 NMS 字段名仍是混淆名（如 aa），但存在无参返回 long[]
                // 的公开方法（aT）；按签名扫描，不依赖具体混淆名。
                for (Method candidate : nmsServer.getClass().getMethods()) {
                    if (candidate.getParameterCount() == 0 && candidate.getReturnType() == long[].class) {
                        Object invoked = candidate.invoke(nmsServer);
                        if (invoked instanceof long[] array) {
                            value = array;
                            break;
                        }
                    }
                }
            }
            if (!(value instanceof long[] times)) {
                return new double[]{-1.0D, -1.0D, 0.0D};
            }
            long[] positive = new long[times.length];
            int count = 0;
            for (long sample : times) {
                if (sample > 0L) {
                    positive[count++] = sample;
                }
            }
            if (count == 0) {
                return new double[]{-1.0D, -1.0D, 0.0D};
            }
            long[] sorted = java.util.Arrays.copyOf(positive, count);
            java.util.Arrays.sort(sorted);
            double sum = 0.0D;
            for (int index = 0; index < count; index++) {
                sum += sorted[index];
            }
            // MinecraftServer.tickTimes 单位为纳秒；除以 1e6 得到毫秒。
            double avgMs = sum / 1_000_000.0D / count;
            int p95Index = Math.min(count - 1, (int) Math.floor(0.95D * (count - 1)));
            double p95Ms = sorted[p95Index] / 1_000_000.0D;
            return new double[]{avgMs, p95Ms, count};
        } catch (Throwable ignored) {
            return new double[]{-1.0D, -1.0D, 0.0D};
        }
    }

    private double[] paperTickMetrics() {
        double mspt = -1.0D;
        double tps = -1.0D;
        Server server = Bukkit.getServer();
        try {
            Method method = server.getClass().getMethod("getAverageTickTime");
            Object value = method.invoke(server);
            if (value instanceof Number number) {
                mspt = number.doubleValue();
            }
        } catch (Throwable ignored) {
            // Spigot 没有 Paper 的 MSPT API，退化为探针 tick 采样并在日志里标明 sampler
        }
        try {
            Method method = server.getClass().getMethod("getTPS");
            Object value = method.invoke(server);
            if (value instanceof double[] values && values.length > 0) {
                tps = values[0];
            }
        } catch (Throwable ignored) {
            // 同上
        }
        return new double[]{mspt, tps};
    }

    private String platformName() {
        String name = Bukkit.getName();
        return name == null || name.isBlank() ? "unknown" : name.replace(' ', '_');
    }

    private Cleanup cleanupSpawned(World world, Set<UUID> baseline, UUID targetId, UUID playerId) {
        if (world == null) {
            return new Cleanup(0, 0);
        }
        int armorStands = 0;
        int arrows = 0;
        for (Entity entity : new ArrayList<>(world.getEntities())) {
            UUID id = entity.getUniqueId();
            if (baseline.contains(id) || id.equals(targetId) || id.equals(playerId)) {
                continue;
            }
            EntityType type = entity.getType();
            if (type == EntityType.ARMOR_STAND) {
                armorStands++;
                entity.remove();
            } else if (type == EntityType.ARROW) {
                arrows++;
                entity.remove();
            } else if (type == EntityType.ITEM) {
                entity.remove();
            }
        }
        return new Cleanup(armorStands, arrows);
    }

    private Set<UUID> worldEntityIds(World world) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (Entity entity : world.getEntities()) {
            ids.add(entity.getUniqueId());
        }
        return ids;
    }

    private int countResidualTestEntities(World world, Set<UUID> baseline, UUID targetId, UUID playerId) {
        int residual = 0;
        for (Entity entity : world.getEntities()) {
            UUID id = entity.getUniqueId();
            if (baseline.contains(id) || id.equals(targetId) || id.equals(playerId)) {
                continue;
            }
            EntityType type = entity.getType();
            if (type == EntityType.ARMOR_STAND || type == EntityType.ARROW || type == EntityType.ITEM
                    || type == EntityType.TEXT_DISPLAY || type == EntityType.BLOCK_DISPLAY
                    || type == EntityType.ITEM_DISPLAY) {
                residual++;
            }
        }
        return residual;
    }

    private int countWorldEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            count += world.getEntities().size();
        }
        return count;
    }

    private int onlinePlayers() {
        return plugin.getServer().getOnlinePlayers().size();
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            out.put((String) pairs[index], pairs[index + 1]);
        }
        return out;
    }

    private static String safe(Throwable error) {
        if (error == null) {
            return "null";
        }
        String message = error.getMessage();
        String text = error.getClass().getSimpleName() + (message == null ? "" : ": " + message);
        return text.replace(',', ';').replaceAll("\\s+", " ");
    }

    private static String safe(String value) {
        return value == null ? "null" : value.replace(',', ';').replaceAll("\\s+", " ");
    }

    private static String stackHead(Throwable error, int limit) {
        if (error == null) {
            return "none";
        }
        StringBuilder builder = new StringBuilder();
        StackTraceElement[] frames = error.getStackTrace();
        for (int index = 0; index < Math.min(limit, frames.length); index++) {
            if (index > 0) {
                builder.append(" <- ");
            }
            builder.append(frames[index].getClassName()).append('#').append(frames[index].getMethodName())
                    .append(':').append(frames[index].getLineNumber());
        }
        return builder.toString();
    }

    private static String quote(String value) {
        if (value == null || value.isEmpty()) {
            return "none";
        }
        return value.replace(',', ';').replaceAll("\\s+", " ");
    }

    private record Cleanup(int armorStands, int arrows) {
    }

    private record Summary(double heapUsedMb, double paperMspt, double paperTps,
                           double nmsMspt, double nmsP95Ms, int nmsTickSamples,
                           long gcCount, long gcTimeMs) {
    }

    private static final class ListeningZombie implements Listener {
        final UUID uuid;
        final LivingEntity living;
        final Location location;
        final AtomicInteger damageEvents = new AtomicInteger();

        ListeningZombie(UUID uuid, LivingEntity living, Location location) {
            this.uuid = uuid;
            this.living = living;
            this.location = location;
        }

        @EventHandler
        public void onDamage(EntityDamageByEntityEvent event) {
            if (event.getEntity() != null && event.getEntity().getUniqueId().equals(this.uuid)) {
                this.damageEvents.incrementAndGet();
            }
        }
    }

    /** 每个 scheduler tick 回调记录与前一次回调的墙钟间隔。 */
    private static final class TickWindow {
        private long first = -1L;
        private long last = -1L;
        private long end = -1L;
        private final List<Long> deltas = new ArrayList<>();

        void reset() {
            first = -1L;
            last = -1L;
            end = -1L;
            deltas.clear();
        }

        void tick() {
            long now = System.nanoTime();
            if (first < 0L) {
                first = now;
            }
            if (last > 0L) {
                deltas.add(now - last);
            }
            last = now;
            end = now;
        }

        int samples() {
            return deltas.size();
        }

        double tps() {
            if (first < 0L || end <= first || deltas.isEmpty()) {
                return 0.0D;
            }
            double seconds = (end - first) / 1_000_000_000.0D;
            return deltas.size() / seconds;
        }

        double avgMs() {
            if (deltas.isEmpty()) {
                return 0.0D;
            }
            long sum = 0L;
            for (long delta : deltas) {
                sum += delta;
            }
            return sum / 1_000_000.0D / deltas.size();
        }

        double maxMs() {
            long max = 0L;
            for (long delta : deltas) {
                max = Math.max(max, delta);
            }
            return max / 1_000_000.0D;
        }

        double p95Ms() {
            if (deltas.isEmpty()) {
                return 0.0D;
            }
            List<Long> sorted = new ArrayList<>(deltas);
            Collections.sort(sorted);
            int index = (int) Math.ceil(sorted.size() * 0.95D) - 1;
            index = Math.max(0, Math.min(sorted.size() - 1, index));
            return sorted.get(index) / 1_000_000.0D;
        }
    }
}
