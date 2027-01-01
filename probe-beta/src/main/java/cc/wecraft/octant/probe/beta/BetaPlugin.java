package cc.wecraft.octant.probe.beta;

import cc.wecraft.octant.api.ApiVersion;
import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.ProbeCounter;
import cc.wecraft.octant.api.attribute.AttributeService;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.platform.PlatformProfile;
import cc.wecraft.octant.api.stat.StatContainer;
import cc.wecraft.octant.api.stat.StatContributionSink;
import cc.wecraft.octant.api.stat.StatContributor;
import cc.wecraft.octant.api.stat.StatDefinition;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatModifier;
import cc.wecraft.octant.api.stat.StatService;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 下游单产物契约探针。
 *
 * <p>这个插件只声明 {@code depend/join-classpath: Octant}，不打包任何
 * Octant 类；启动后通过公开 API 完成一次属性读写闭环。它验证的不是
 * “类能看到”，而是“下游能按同一份契约读到正确的 stat 计算结果”。</p>
 *
 * <p>同时输出 {@code apiVersion} 与 {@code PlatformProfile} 指纹，作为
 * Aetheris O2/O3/O4 的四端验收证据。</p>
 */
public final class BetaPlugin extends JavaPlugin {

    private static final String SOURCE = "probe:downstream";
    private static final String CONTRIBUTOR_SOURCE = "probe:downstream-contrib";
    private static final StatKey CONTRIBUTOR_KEY = StatKey.parse("probe:downstream-contrib");
    private static final StatKey REVOCABLE_KEY = StatKey.parse("probe:revocable");
    private static final UUID FIXED_PLAYER = UUID.nameUUIDFromBytes(
            "probe-downstream-player".getBytes(StandardCharsets.UTF_8));

    private boolean probed;

    @Override
    public void onEnable() {
        int next = ProbeCounter.increment();
        getLogger().info("Beta probe hit: next=" + next + ", value=" + ProbeCounter.value());

        // 等 Octant 的模块启用完成后再读服务；不依赖探针 A 的加载顺序。
        getServer().getScheduler().runTaskLater(this, this::probeOnce, 1L);
    }

    private void probeOnce() {
        if (probed) {
            return;
        }
        probed = true;
        try {
            getLogger().info("probe-downstream " + runDownstreamProbe());
        } catch (Throwable failure) {
            getLogger().log(Level.SEVERE, "probe-downstream passed=false reason="
                    + failure.getClass().getSimpleName() + ": " + failure.getMessage(), failure);
        }
    }

    private String runDownstreamProbe() {
        if (!Octant.isInstalled()) {
            return "passed=false reason=octant-not-installed";
        }

        ApiVersion apiVersion = Octant.api().apiVersion();
        PlatformProfile platform = Octant.api().platform();
        if (!apiVersion.isAtLeast(ApiVersion.of(1, 1, 0))) {
            return "passed=false reason=api-too-old api=" + apiVersion;
        }

        // O12：平台功能位必须按运行时快照发布，不能只给版本线布尔。
        if (!platform.supports(PlatformCapability.CORE)) {
            return "passed=false reason=platform-core-capability-missing";
        }
        boolean attributeApply = platform.supports(PlatformCapability.ATTRIBUTE_APPLY);
        if (attributeApply == platform.compatible()) {
            return "passed=false reason=attribute-apply-bit-inconsistent compat="
                    + platform.compatible() + " bit=" + attributeApply;
        }
        boolean itemModel = platform.supports(PlatformCapability.ITEM_MODEL);
        if (platform.supports(PlatformCapability.NATIVE_DIALOG)
                || platform.supports(PlatformCapability.DISPLAY_INTERPOLATION)) {
            return "passed=false reason=unimplemented-platform-capability-advertised";
        }

        StatService stats = Octant.api().services().find(StatService.class).orElse(null);
        if (stats == null) {
            return "passed=false reason=stat-service-missing platform=" + platform.fingerprint();
        }
        AttributeService attributes = Octant.api().services().find(AttributeService.class).orElse(null);
        String attribute = attributes == null
                ? "missing"
                : attributes.find("max_health").map(handle -> handle.key()).orElse("unavailable");

        StatKey key = StatKey.parse("probe:negative");
        stats.registerKey(StatDefinition.of(key, 0.0, -100.0, 80.0));

        // 固定 UUID + 先清来源，保证重复启动不会把上一次的修饰符带进来。
        stats.invalidate(FIXED_PLAYER);
        StatContainer container = stats.container(FIXED_PLAYER);
        container.removeModifiers(SOURCE);
        container.setBase(key, 0.0);

        container.addModifier(StatModifier.flat(key, -2.0, SOURCE));
        double flat = container.get(key);
        requireClose("flat", flat, -2.0);

        container.addModifier(StatModifier.percent(key, 0.10, SOURCE));
        double percent = container.get(key);
        requireClose("percent", percent, -2.2);

        int removed = container.removeModifiers(SOURCE);
        double finalValue = container.get(key);
        requireClose("remove", finalValue, 0.0);
        if (removed != 2) {
            throw new IllegalStateException("expected 2 modifiers removed, got " + removed);
        }
        if (!stats.keys().contains(key)) {
            throw new IllegalStateException("registered key missing from keys()");
        }

        // 下游贡献者：编译期只依赖 API，运行期由 Octant 统一应用、刷新、注销。
        stats.registerKey(StatDefinition.of(CONTRIBUTOR_KEY, 10.0, -100.0, 80.0));
        stats.unregisterContributor(CONTRIBUTOR_SOURCE);
        StatContainer contribContainer = stats.container(FIXED_PLAYER);
        contribContainer.setBase(CONTRIBUTOR_KEY, 10.0);
        MutableContributor contributor = new MutableContributor(5.0, 0.10);
        stats.registerContributor(contributor);
        double contributed = contribContainer.get(CONTRIBUTOR_KEY);
        requireClose("contributor", contributed, 16.5);

        contributor.set(6.0, 0.0);
        stats.refreshContributors(FIXED_PLAYER);
        double refreshed = contribContainer.get(CONTRIBUTOR_KEY);
        requireClose("contributor-refresh", refreshed, 16.0);

        stats.unregisterContributor(CONTRIBUTOR_SOURCE);
        double afterContribRemove = contribContainer.get(CONTRIBUTOR_KEY);
        requireClose("contributor-remove", afterContribRemove, 10.0);

        // O9：下游侧注销自定义键；定义、基础值、修饰符都必须清掉，读 0 后可重注册。
        stats.registerKey(StatDefinition.of(REVOCABLE_KEY, 10.0, 0.0, 100.0));
        contribContainer.setBase(REVOCABLE_KEY, 20.0);
        contribContainer.addModifier(StatModifier.flat(REVOCABLE_KEY, 5.0, "probe:revocable"));
        double revocableBefore = contribContainer.get(REVOCABLE_KEY);
        Optional<StatDefinition> removedDefinition = stats.unregisterKey(REVOCABLE_KEY);
        double revoked = contribContainer.get(REVOCABLE_KEY);
        if (removedDefinition.isEmpty()
                || stats.definition(REVOCABLE_KEY).isPresent()
                || stats.keys().contains(REVOCABLE_KEY)
                || contribContainer.keys().contains(REVOCABLE_KEY)
                || !contribContainer.modifiers(REVOCABLE_KEY).isEmpty()) {
            throw new IllegalStateException("unregister-key residue detected");
        }
        requireClose("revoked", revoked, 0.0);
        stats.registerKey(StatDefinition.of(REVOCABLE_KEY, 10.0, 0.0, 100.0));
        double reRegistered = contribContainer.get(REVOCABLE_KEY);
        requireClose("re-registered", reRegistered, 10.0);

        stats.flush();
        return "passed=true"
                + " api=" + apiVersion
                + " platform=" + platform.fingerprint()
                + " caps=" + platform.capabilityFingerprint()
                + " attr=" + attribute
                + " attrApply=" + attributeApply
                + " itemModel=" + itemModel
                + " key=" + key.key()
                + " flat=" + flat
                + " percent=" + percent
                + " removed=" + removed
                + " final=" + finalValue
                + " contributor=" + contributed
                + " contributorRefreshed=" + refreshed
                + " contributorRemoved=" + afterContribRemove
                + " revokedBefore=" + revocableBefore
                + " revoked=" + revoked
                + " reRegistered=" + reRegistered;
    }

    private static final class MutableContributor implements StatContributor {

        private final String source = CONTRIBUTOR_SOURCE;
        private volatile double flat;
        private volatile double percent;

        MutableContributor(double flat, double percent) {
            this.flat = flat;
            this.percent = percent;
        }

        void set(double flat, double percent) {
            this.flat = flat;
            this.percent = percent;
        }

        @Override
        public String source() {
            return source;
        }

        @Override
        public void contribute(UUID player, StatContributionSink sink) {
            if (flat != 0.0) {
                sink.flat(CONTRIBUTOR_KEY, flat);
            }
            if (percent != 0.0) {
                sink.percent(CONTRIBUTOR_KEY, percent);
            }
        }
    }

    private static void requireClose(String name, double actual, double expected) {
        if (Math.abs(actual - expected) > 0.000001) {
            throw new IllegalStateException(name + " expected " + expected + ", got " + actual);
        }
    }
}
