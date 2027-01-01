package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.platform.PlatformProfile;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 平台画像的内核实现。
 *
 * <p>所有 Bukkit/运行时读取都集中在构造期，之后只返回不可变值；这样下游
 * 在启动指纹、日志与降级判断中看到的是同一份快照，不会因服务端状态变化
 * 出现前后不一致。</p>
 */
final class SimplePlatformProfile implements PlatformProfile {

    private final String line;
    private final String serverVersion;
    private final int javaVersion;
    private final boolean compatible;
    private final boolean folia;
    private final Set<PlatformCapability> capabilities;

    SimplePlatformProfile() {
        this.line = OctantPlatform.line();
        this.serverVersion = readServerVersion();
        this.javaVersion = Runtime.version().feature();
        this.compatible = "v26".equals(line) && !serverVersion.matches("26\\.1(?:\\..*)?");
        this.folia = detectFolia();
        this.capabilities = detectCapabilities();
    }

    @Override
    public String line() {
        return line;
    }

    @Override
    public String serverVersion() {
        return serverVersion;
    }

    @Override
    public int javaVersion() {
        return javaVersion;
    }

    @Override
    public boolean compatible() {
        return compatible;
    }

    @Override
    public boolean folia() {
        return folia;
    }

    @Override
    public Set<PlatformCapability> capabilities() {
        return capabilities;
    }

    /**
     * 平台功能位只做保守发布：
     *
     * <p>{@link PlatformCapability#ATTRIBUTE_APPLY} 需要 Bukkit 属性 API 存在且
     * 当前不在未验证 26.x 小版本的 compat 模式；未知小版本仍保留属性读取与
     * {@code AttributeService} 查询，但关闭写入，交给下游按位降级。</p>
     *
     * <p>{@link PlatformCapability#ITEM_MODEL} 按运行时是否存在
     * {@code ItemMeta#setItemModel(NamespacedKey)} 发布；1.21.11 与 26.x 现役
     * 基线为 true，缺少该方法的低版本或平台为 false，下游按位降级到材质 /
     * {@code custom_model_data}。</p>
     *
     * <p>{@link PlatformCapability#NATIVE_DIALOG} 与
     * {@link PlatformCapability#DISPLAY_INTERPOLATION} 尚未适配实现，
     * 不因服务端类存在就误报，等对应平台服务和实机验证落地后再发布。</p>
     */
    private Set<PlatformCapability> detectCapabilities() {
        EnumSet<PlatformCapability> detected = EnumSet.of(PlatformCapability.CORE);
        if (!compatible && attributeApiPresent()) {
            detected.add(PlatformCapability.ATTRIBUTE_APPLY);
        }
        if (itemModelApiPresent()) {
            detected.add(PlatformCapability.ITEM_MODEL);
        }
        return Collections.unmodifiableSet(detected);
    }

    private static boolean itemModelApiPresent() {
        try {
            ItemMeta.class.getMethod("setItemModel", NamespacedKey.class);
            return true;
        } catch (NoSuchMethodException | LinkageError | SecurityException ignored) {
            return false;
        }
    }

    private static boolean attributeApiPresent() {
        try {
            Class.forName("org.bukkit.attribute.Attribute");
            Class.forName("org.bukkit.attribute.AttributeInstance");
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static String readServerVersion() {
        String raw = Bukkit.getBukkitVersion();
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        int suffix = raw.indexOf('-');
        String version = (suffix > 0 ? raw.substring(0, suffix) : raw).trim();
        // Paper 26 线会返回 26.3.build.271；对外只保留服务端主版本。
        return version.replaceFirst("^(\\d+\\.\\d+)\\.build\\.\\d+$", "$1");
    }

    private static boolean detectFolia() {
        if ("folia".equalsIgnoreCase(Bukkit.getName())) {
            return true;
        }
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
