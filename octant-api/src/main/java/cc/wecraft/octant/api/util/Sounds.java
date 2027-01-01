package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Objects;

/**
 * 音效播放小工具。
 *
 * <p>只接受“声音键”字符串，不用 {@code org.bukkit.Sound} 枚举。原因是声音在
 * 1.21 之后由数据包注册表提供，枚举常量会随版本增删；写
 * {@code minecraft:block.note_block.pling} 这类键在 1.21.x 与 26.x 都稳定。
 * 没有命名空间前缀的键自动补 {@code minecraft:}。</p>
 *
 * <p>播放目标分两种：{@link #play(Player, String, float, float)} 只给单个玩家；
 * {@link #play(Location, String, float, float)} 在世界上播放，附近玩家都能听到。
 * 音量小于 0 按 0 处理，音高夹到 {@code 0.5..2.0}；NaN、无穷大或空键直接返回
 * false，不抛异常。</p>
 */
public final class Sounds {

    private static final float MIN_PITCH = 0.5F;
    private static final float MAX_PITCH = 2.0F;

    private Sounds() {
    }

    /**
     * 给单个玩家播放声音，位置取玩家当前位置。
     *
     * <p>玩家为空或已失效、声音键为空、音量或音高非有限值时返回 false。</p>
     */
    public static boolean play(Player player, String soundKey, float volume, float pitch) {
        if (player == null || !player.isValid()) {
            return false;
        }
        return playAt(player, player.getLocation(), soundKey, volume, pitch);
    }

    /**
     * 给单个玩家在指定位置播放声音；位置必须在玩家所在世界。
     */
    public static boolean play(Player player, Location location, String soundKey,
                               float volume, float pitch) {
        if (player == null || !player.isValid()) {
            return false;
        }
        return playAt(player, location, soundKey, volume, pitch);
    }

    /**
     * 在世界上播放声音，附近玩家都能听到；位置为空或世界未加载返回 false。
     */
    public static boolean play(Location location, String soundKey, float volume, float pitch) {
        Objects.requireNonNull(location, "location");
        World world = location.getWorld();
        String key = normalize(soundKey);
        if (world == null || key == null || !validVolume(volume) || !validPitch(pitch)) {
            return false;
        }
        world.playSound(location, key, clampVolume(volume), clampPitch(pitch));
        return true;
    }

    /**
     * 停止单个玩家正在播放的指定声音；空键返回 false。
     */
    public static boolean stop(Player player, String soundKey) {
        if (player == null || !player.isValid()) {
            return false;
        }
        String key = normalize(soundKey);
        if (key == null) {
            return false;
        }
        player.stopSound(key);
        return true;
    }

    private static boolean playAt(Player player, Location location, String soundKey,
                                  float volume, float pitch) {
        if (location == null) {
            return false;
        }
        World world = location.getWorld();
        if (world == null || !world.getUID().equals(player.getWorld().getUID())) {
            return false;
        }
        String key = normalize(soundKey);
        if (key == null || !validVolume(volume) || !validPitch(pitch)) {
            return false;
        }
        player.playSound(location, key, clampVolume(volume), clampPitch(pitch));
        return true;
    }

    private static String normalize(String soundKey) {
        if (soundKey == null || soundKey.isBlank()) {
            return null;
        }
        String key = soundKey.trim();
        return key.indexOf(':') >= 0 ? key : "minecraft:" + key;
    }

    private static boolean validVolume(float volume) {
        return Float.isFinite(volume);
    }

    private static boolean validPitch(float pitch) {
        return Float.isFinite(pitch);
    }

    private static float clampVolume(float volume) {
        return Math.max(0.0F, volume);
    }

    private static float clampPitch(float pitch) {
        return Math.min(MAX_PITCH, Math.max(MIN_PITCH, pitch));
    }
}
