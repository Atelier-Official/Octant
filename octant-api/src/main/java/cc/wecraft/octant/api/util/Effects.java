package cc.wecraft.octant.api.util;

import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.LivingEntity;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 药水效果（状态）的施加、查询与清理。
 *
 * <p>下游写“加速 3 秒”“抗性 II 10 秒”“驱散全部增益”时，一般会写一遍
 * {@code target.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 1))}，
 * 再补一套“已有更强的不覆盖”“重复施加要不要刷新”的判断。本类把类型解析、
 * 叠加规则与空值口径固定下来。</p>
 *
 * <p>效果类型用字符串键（{@code speed}、{@code minecraft:haste}、{@code SLOWNESS}），
 * 不引用 {@code PotionEffectType} 常量——和 {@link Sounds} 一样，绕开版本增删枚举
 * 常量导致的 {@code NoSuchFieldError}。叠加规则是“只升不降”：放大器更高才覆盖，
 * 放大器相同则时长更长才覆盖，其余情况直接返回 {@code false}，调用方能区分
 * “写进去了”和“本来就更强”。</p>
 */
public final class Effects {

    private Effects() {
    }

    /**
     * 按字符串键解析效果类型；无法识别时返回空。
     *
     * <p>接受 {@code speed}、{@code SPEED}、{@code minecraft:speed} 三种写法，
     * 空串、空白与非法键一律返回空，不抛异常。</p>
     */
    public static Optional<PotionEffectType> type(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        NamespacedKey namespaced;
        try {
            namespaced = normalized.indexOf(':') >= 0
                    ? NamespacedKey.fromString(normalized)
                    : NamespacedKey.minecraft(normalized);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
        if (namespaced == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(Registry.EFFECT.get(namespaced));
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    /**
     * 施加效果，默认非环境音、显示粒子；返回是否真的写入。
     */
    public static boolean apply(LivingEntity target, String key, int durationTicks, int amplifier) {
        return apply(target, key, durationTicks, amplifier, false, true);
    }

    /**
     * 按时长施加效果；不足 1 tick 直接返回 {@code false}。
     */
    public static boolean apply(LivingEntity target, String key, Duration duration, int amplifier) {
        Objects.requireNonNull(duration, "duration");
        long ticks = duration.toMillis() / 50L;
        if (ticks <= 0L) {
            return false;
        }
        return apply(target, key, (int) Math.min(ticks, Integer.MAX_VALUE), amplifier, false, true);
    }

    /**
     * 施加效果，可指定是否环境音与是否显示粒子。
     *
     * <p>返回 {@code false} 的四种情况：目标为空或已失效、时长非正、类型无法识别、
     * 目标身上已有更强或更久的同种效果。放大器为负按 0 处理。</p>
     */
    public static boolean apply(LivingEntity target, String key, int durationTicks, int amplifier,
                                boolean ambient, boolean particles) {
        if (target == null || !target.isValid() || target.isDead() || durationTicks <= 0) {
            return false;
        }
        Optional<PotionEffectType> type = type(key);
        if (type.isEmpty()) {
            return false;
        }
        int level = Math.max(0, amplifier);
        PotionEffect existing = target.getPotionEffect(type.get());
        if (existing != null) {
            if (existing.getAmplifier() > level) {
                return false;
            }
            if (existing.getAmplifier() == level && existing.getDuration() >= durationTicks) {
                return false;
            }
        }
        PotionEffect effect = new PotionEffect(type.get(), durationTicks, level, ambient, particles, particles);
        return target.addPotionEffect(effect, true);
    }

    /**
     * 移除单个效果；返回是否原本存在。
     */
    public static boolean clear(LivingEntity target, String key) {
        if (target == null) {
            return false;
        }
        Optional<PotionEffectType> type = type(key);
        if (type.isEmpty() || !target.hasPotionEffect(type.get())) {
            return false;
        }
        target.removePotionEffect(type.get());
        return true;
    }

    /**
     * 清空目标身上的全部效果；返回移除条数。
     */
    public static int clearAll(LivingEntity target) {
        if (target == null) {
            return 0;
        }
        List<PotionEffect> active = new ArrayList<>(target.getActivePotionEffects());
        for (PotionEffect effect : active) {
            target.removePotionEffect(effect.getType());
        }
        return active.size();
    }

    /**
     * 是否带有指定效果。
     */
    public static boolean has(LivingEntity target, String key) {
        return active(target, key).isPresent();
    }

    /**
     * 效果等级（amplifier，0 起始）；不存在返回 -1。
     */
    public static int amplifier(LivingEntity target, String key) {
        return active(target, key).map(PotionEffect::getAmplifier).orElse(-1);
    }

    /**
     * 剩余 tick；不存在返回 -1。
     */
    public static int remainingTicks(LivingEntity target, String key) {
        return active(target, key).map(PotionEffect::getDuration).orElse(-1);
    }

    /**
     * 取指定的效果实例，便于读取是否环境音、是否显示粒子。
     */
    public static Optional<PotionEffect> active(LivingEntity target, String key) {
        if (target == null) {
            return Optional.empty();
        }
        return type(key).map(target::getPotionEffect).filter(Objects::nonNull);
    }

    /**
     * 当前全部效果的键名（{@code minecraft:speed} 形式），按字母序排列，便于日志对比。
     */
    public static List<String> activeKeys(LivingEntity target) {
        if (target == null) {
            return List.of();
        }
        List<String> keys = new ArrayList<>();
        for (PotionEffect effect : target.getActivePotionEffects()) {
            keys.add(effect.getType().getKey().toString());
        }
        keys.sort(String::compareTo);
        return List.copyOf(keys);
    }
}
