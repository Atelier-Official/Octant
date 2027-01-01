package cc.wecraft.octant.api.animation;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 一段服务端时间线定义：时长、循环、优先级与若干标量轨道。
 *
 * <p>定义本身不可变且自洽：ID 为 {@code <namespace>:<path>}，时长必须为正，
 * 轨道至少一条且名字唯一，所有关键帧 tick 不得超过 {@code durationTicks}。
 * 模块级上限（轨道数、单轨关键帧数、时长）由
 * {@link AnimationService#register(AnimationDefinition)} 按
 * {@link AnimationLimits} 校验。</p>
 *
 * @param id            时间线 ID，格式 {@code <namespace>:<path>}
 * @param durationTicks 时长（tick），必须 {@code > 0}
 * @param loop          是否循环播放
 * @param priority      默认优先级，数值越大越优先
 * @param tracks        至少一条轨道，按声明顺序保留
 */
public record AnimationDefinition(
        String id,
        long durationTicks,
        boolean loop,
        int priority,
        List<AnimationTrack> tracks
) {

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern PATH = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    public AnimationDefinition {
        id = Objects.requireNonNull(id, "id").trim();
        if (!isValidId(id)) {
            throw new IllegalArgumentException("invalid animation id: " + id
                    + " (expected <namespace>:<path>)");
        }
        if (durationTicks <= 0L) {
            throw new IllegalArgumentException("durationTicks must be > 0, got " + durationTicks);
        }
        tracks = List.copyOf(Objects.requireNonNull(tracks, "tracks"));
        if (tracks.isEmpty()) {
            throw new IllegalArgumentException("animation " + id + " must declare at least one track");
        }
        Set<String> names = new HashSet<>();
        for (AnimationTrack track : tracks) {
            Objects.requireNonNull(track, "track");
            if (!names.add(track.name())) {
                throw new IllegalArgumentException("duplicate track name: " + track.name());
            }
            if (track.endTick() > durationTicks) {
                throw new IllegalArgumentException("track " + track.name()
                        + " keyframe tick " + track.endTick()
                        + " exceeds duration " + durationTicks);
            }
        }
    }

    /** 按名字查找轨道。 */
    public Optional<AnimationTrack> track(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (AnimationTrack track : tracks) {
            if (track.name().equals(name)) {
                return Optional.of(track);
            }
        }
        return Optional.empty();
    }

    /**
     * 是否为合法的 {@code <namespace>:<path>} 时间线 ID。
     */
    public static boolean isValidId(String id) {
        if (id == null) {
            return false;
        }
        String value = id.trim();
        int separator = value.indexOf(':');
        if (separator <= 0 || separator != value.lastIndexOf(':') || separator == value.length() - 1) {
            return false;
        }
        return NAMESPACE.matcher(value.substring(0, separator)).matches()
                && PATH.matcher(value.substring(separator + 1)).matches();
    }
}
