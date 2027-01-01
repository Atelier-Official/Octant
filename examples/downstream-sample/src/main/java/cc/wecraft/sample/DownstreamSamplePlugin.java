package cc.wecraft.sample;

import cc.wecraft.octant.api.ApiVersion;
import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.item.ItemBuilder;
import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.ui.MenuIcon;
import cc.wecraft.octant.api.util.Times;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.List;

/**
 * 下游插件样例（也是可复制的 starter）：只 import {@code cc.wecraft.octant.api} 的公开类型。
 *
 * <p>它证明三件事：按仓库坐标 {@code cc.wecraft:octant-api} 能编译下游；同一 jar 携带
 * Paper {@code join-classpath} 与 Spigot {@code depend: [Octant]} 两份描述符可在四端加载；
 * 启动期版本门禁、能力位降级与菜单模型读回契约可运行。真实接入见 {@code docs/06 §7} 与
 * {@code docs/55-下游快速接入与定位校准.md}。</p>
 */
public final class DownstreamSamplePlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        if (!Octant.isInstalled()) {
            getLogger().severe("Downstream sample: passed=false, reason=octant-not-installed");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        OctantApi api = Octant.api();
        // 下游启动门禁：编译期与运行期同一 MINOR，使用 ApiVersion 判断，不比较版本字符串。
        ApiVersion runtimeVersion = ApiVersion.parse(api.apiVersion().toString());
        if (!runtimeVersion.isAtLeast(ApiVersion.of(1, 3, 0))) {
            getLogger().severe("Downstream sample: passed=false, reason=api-version, api=" + runtimeVersion);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("Octant " + api.version() + " / api " + api.apiVersion());

        // 兼容夹具：旧 5 参构造与新 7 参/withModel 构造都必须随 octant-api 编译并保持字段语义。
        List<MenuIcon> icons = List.of(legacyIcon(), modeledIcon(), withModelIcon());
        boolean iconContract = icons.size() == 3
                && legacyIcon().itemModel().isEmpty()
                && legacyIcon().customModelData() == 0
                && "scoria:vessel_rank_02".equals(modeledIcon().itemModel())
                && modeledIcon().customModelData() == 1001
                && "scoria:vessel_rank_02".equals(withModelIcon().itemModel())
                && withModelIcon().customModelData() == 1001;
        if (!iconContract) {
            getLogger().severe("Downstream sample: passed=false, reason=menu-icon");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        boolean itemReady = api.isReady(Capability.ITEM);
        boolean itemModelCap = api.platform().supports(PlatformCapability.ITEM_MODEL);
        boolean modelMeta = false;
        if (itemReady) {
            ItemRef sword = ItemRef.parse("mmoitems:SWORD:LONG_SWORD");
            StatKey attack = StatKey.of("octant", "attack-power");
            long cooldownTicks = Times.ticks(Duration.ofSeconds(3));
            getLogger().info("样例：" + sword.key() + " / " + attack.key() + " / 冷却 " + cooldownTicks + " tick");
            if (itemModelCap) {
                modelMeta = matchesModeledMeta(renderSample(modeledIcon()), "scoria:vessel_rank_02", 1001);
                if (!modelMeta) {
                    getLogger().severe("Downstream sample: passed=false, reason=model-meta");
                    getServer().getPluginManager().disablePlugin(this);
                    return;
                }
            }
        } else {
            getLogger().warning("Octant ITEM 模块未就绪，跳过物品与菜单模型示例");
        }

        getLogger().info("Downstream sample: passed=true"
                + ", versionGate=ok"
                + ", api=" + runtimeVersion
                + ", itemReady=" + itemReady
                + ", itemModelCap=" + itemModelCap
                + ", menuIcons=" + icons.size()
                + ", legacyItemModel=" + !legacyIcon().itemModel().isEmpty()
                + ", modeledItemModel=" + modeledIcon().itemModel()
                + ", customModelData=" + modeledIcon().customModelData()
                + ", modelMeta=" + modelMeta);
    }

    /** 1.2.0 旧五参调用：保留作为二进制/源码兼容回归夹具。 */
    static MenuIcon legacyIcon() {
        return new MenuIcon("clock", "<yellow>Legacy</yellow>", List.of("<gray>five-arg</gray>"), 1, false);
    }

    /** 1.3.0 七参调用：item_model + custom_model_data。 */
    static MenuIcon modeledIcon() {
        return new MenuIcon("clock", "<yellow>Modeled</yellow>", List.of("<gray>seven-arg</gray>"), 1, true,
                "scoria:vessel_rank_02", 1001);
    }

    /** 链式 API：withLore/glowing 不得丢失模型字段。 */
    static MenuIcon withModelIcon() {
        return MenuIcon.named("paper", "<green>WithModel</green>")
                .withLore(List.of("<gray>with-model</gray>"))
                .glowing(true)
                .withModel("scoria:vessel_rank_02", 1001);
    }

    /** 真实下游会由 MenuService 渲染；这里只演示 ItemBuilder 同款模型字段写法。 */
    static ItemStack renderSample(MenuIcon icon) {
        ItemBuilder builder = ItemBuilder.of(Material.STONE)
                .name(icon.name())
                .lore(icon.lore())
                .customModelData(icon.customModelData());
        if (!icon.itemModel().isBlank()) {
            builder.itemModel(icon.itemModel());
        }
        return builder.build();
    }

    /** 渲染后读回 meta 的最小断言：供下游烟测复用。 */
    static boolean matchesModeledMeta(ItemStack stack, String expectedModel, int expectedCustomModelData) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null || expectedModel == null) {
            return false;
        }
        NamespacedKey expected = NamespacedKey.fromString(expectedModel);
        return expected != null
                && meta.hasItemModel()
                && expected.equals(meta.getItemModel())
                && meta.hasCustomModelData()
                && meta.getCustomModelData() == expectedCustomModelData;
    }
}
