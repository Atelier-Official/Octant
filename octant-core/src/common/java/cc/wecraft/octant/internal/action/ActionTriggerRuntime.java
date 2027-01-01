package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionService;
import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 内置触发器的监听实现。
 *
 * <p>P2 只覆盖 6 类基础触发器；P4 按 MMOItems 的 13 个物品触发器补齐实体交互、
 * 攻击、破坏/放置、耐久、消耗、丢弃、拾取与换手。物品条件优先走
 * {@link ItemKeyMatcher}，再通过可选的 {@link ItemService} 识别厂商物品；
 * item 模块未启用时仍能匹配原版和 PDC 键。</p>
 *
 * <p>物品专属 {@code timer} 不再对每个玩家无条件执行：只有背包（含盔甲、副手）
 * 中存在匹配物品时才触发，真正对齐 MMOItems 的“持有该物品每秒一次”。</p>
 */
public final class ActionTriggerRuntime implements Listener {

    private final ActionService service;
    private final OctantScheduler scheduler;
    private final List<OctantTask> timerTasks = new ArrayList<>();

    public ActionTriggerRuntime(ActionService service, OctantScheduler scheduler) {
        this.service = service;
        this.scheduler = scheduler;
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        boolean right = event.getAction() == Action.RIGHT_CLICK_AIR
                || event.getAction() == Action.RIGHT_CLICK_BLOCK;
        boolean left = event.getAction() == Action.LEFT_CLICK_AIR
                || event.getAction() == Action.LEFT_CLICK_BLOCK;
        if (!right && !left) {
            return;
        }
        ItemStack item = heldItem(player, event.getItem());
        String blockKey = event.getClickedBlock() == null
                ? ""
                : event.getClickedBlock().getType().getKey().toString();
        if (right) {
            runMatching(player, "right-click", item, "", player.isSneaking());
            runMatching(player, "interact-block", item, blockKey, player.isSneaking());
        }
        if (left) {
            runMatching(player, "left-click", item, blockKey, player.isSneaking());
        }
    }

    @EventHandler
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.isCancelled() || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        runMatching(player, "right-click-entity", heldItem(player, null), "",
                player.isSneaking());
    }

    @EventHandler
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.isCancelled() || !(event.getDamager() instanceof Player player)) {
            return;
        }
        runMatching(player, "attack", heldItem(player, null), "", player.isSneaking());
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Player player = event.getPlayer();
        runMatching(player, "block-break", heldItem(player, null), "", player.isSneaking());
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Player player = event.getPlayer();
        runMatching(player, "block-place", event.getItemInHand(), "", player.isSneaking());
    }

    @EventHandler
    public void onItemBreak(PlayerItemBreakEvent event) {
        Player player = event.getPlayer();
        runMatching(player, "item-break", event.getBrokenItem(), "", player.isSneaking());
    }

    @EventHandler
    public void onConsume(PlayerItemConsumeEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Player player = event.getPlayer();
        runMatching(player, "consume", event.getItem(), "", player.isSneaking());
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Player player = event.getPlayer();
        runMatching(player, "drop", event.getItemDrop().getItemStack(), "", player.isSneaking());
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent event) {
        if (event.isCancelled() || !(event.getEntity() instanceof Player player)) {
            return;
        }
        runMatching(player, "pickup", event.getItem().getItemStack(), "", player.isSneaking());
    }

    @EventHandler
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Player player = event.getPlayer();
        // 事件触发时交换尚未发生：副手物品即将进入主手，主手物品即将进入副手。
        runMatching(player, "swap-to-mainhand", event.getOffHandItem(), "", player.isSneaking());
        runMatching(player, "swap-to-offhand", event.getMainHandItem(), "", player.isSneaking());
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return;
        }
        runMatching(event.getPlayer(), "sneak", null, "", true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        runMatching(player, "damage", null, "", player.isSneaking());
    }

    /** 重新登记 timer；重载技能后由模块调用。 */
    public void refreshTimers() {
        for (OctantTask task : timerTasks) {
            task.cancel();
        }
        timerTasks.clear();
        if (!service.triggers().enabled("timer")) {
            return;
        }
        for (ActionLine line : service.all()) {
            if (!line.timed()) {
                continue;
            }
            long period = line.triggerIntervalTicks();
            OctantTask task = scheduler.timer(period, period, () -> {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (!line.triggerItem().isBlank()
                            && !inventoryContains(player, line.triggerItem())) {
                        continue;
                    }
                    runner().run(context(player, "timer", null), line);
                }
            });
            timerTasks.add(task);
        }
    }

    public void close() {
        for (OctantTask task : timerTasks) {
            task.cancel();
        }
        timerTasks.clear();
    }

    private void runMatching(Player player, String trigger, ItemStack item, String blockKey,
                             boolean sneaking) {
        runMatching(player, trigger, item, blockKey, sneaking, Map.of());
    }

    private void runMatching(Player player, String trigger, ItemStack item, String blockKey,
                             boolean sneaking, Map<String, String> placeholders) {
        if (!service.triggers().enabled(trigger)) {
            return;
        }
        for (ActionLine line : service.all()) {
            if (!trigger.equals(line.triggerType())) {
                continue;
            }
            if (line.triggerSneak() && !sneaking) {
                continue;
            }
            if (ActionExecutionGuard.active(player.getUniqueId(), line.id())) {
                // 当前技能同步触发的嵌套事件不再回打同一技能，避免伤害/交互递归。
                continue;
            }
            if (!line.triggerItem().isBlank()) {
                boolean itemMatches = matchesItem(item, line.triggerItem());
                boolean blockMatches = "interact-block".equals(trigger)
                        && ItemKeyMatcher.matchesKey(blockKey, line.triggerItem());
                if (!itemMatches && !blockMatches) {
                    continue;
                }
            }
            runner().run(context(player, trigger, item, placeholders), line);
        }
    }

    /**
     * 下游自定义触发器的统一入口。
     *
     * <p>只接受已注册的自定义类型：内置触发器的入口是各自的 Bukkit 事件，
     * 允许从代码里再补一刀会让同一事件重复触发，所以这里直接拒绝。
     * 调用方必须在主线程；目标与物品匹配不参与，自定义触发器只看 caster 与触发器名。</p>
     *
     * @return 实际受理的技能条数；类型未注册、未启用、玩家不在线或非主线程时为 0
     */
    public int fire(UUID casterId, String trigger, Map<String, String> placeholders) {
        if (casterId == null || trigger == null || trigger.isBlank()) {
            return 0;
        }
        if (!Bukkit.isPrimaryThread()) {
            return 0;
        }
        String type = ActionTriggerTypes.canonical(trigger);
        if (!service.triggers().custom(type) || !service.triggers().enabled(type)) {
            return 0;
        }
        Player player = Bukkit.getPlayer(casterId);
        if (player == null || !player.isOnline()) {
            return 0;
        }
        int before = 0;
        for (ActionLine line : service.all()) {
            if (type.equals(line.triggerType())) {
                before++;
            }
        }
        if (before == 0) {
            return 0;
        }
        runMatching(player, type, null, "", false, placeholders == null ? Map.of() : placeholders);
        return before;
    }

    /**
     * 物品匹配：先走通用 PDC/原版匹配，再让 item 模块识别厂商物品。
     * item 模块未启用或 provider 不可用时，退回通用匹配。
     */
    private boolean matchesItem(ItemStack item, String configured) {
        if (item == null || configured == null || configured.isBlank()) {
            return false;
        }
        if (ItemKeyMatcher.matches(item, configured)) {
            return true;
        }
        ItemService items = Octant.api().services().find(ItemService.class).orElse(null);
        if (items == null) {
            return false;
        }
        try {
            ItemRef expected = ItemRef.parse(configured);
            return items.identify(item)
                    .map(identified -> expected.sameItem(identified))
                    .orElse(false);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean inventoryContains(Player player, String configured) {
        for (ItemStack stack : player.getInventory().getContents()) {
            if (matchesItem(stack, configured)) {
                return true;
            }
        }
        return false;
    }

    private static ItemStack heldItem(Player player, ItemStack eventItem) {
        if (eventItem != null) {
            return eventItem;
        }
        return player.getInventory().getItemInMainHand();
    }

    private cc.wecraft.octant.api.action.ActionRunner runner() {
        return service.runner();
    }

    private static ActionContext context(Player player, String trigger, ItemStack item) {
        return context(player, trigger, item, Map.of());
    }

    private static ActionContext context(Player player, String trigger, ItemStack item,
                                         Map<String, String> placeholders) {
        Map<String, Object> variables = item == null || item.getType().isAir()
                ? Map.of()
                : Map.of("item", item);
        return new ActionContext(
                player.getUniqueId(),
                null,
                player.getWorld().getName(),
                trigger,
                placeholders,
                variables);
    }
}
