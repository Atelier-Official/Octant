package cc.wecraft.octant.api.animation;

/**
 * 动画模块限额。
 *
 * <p>默认值（同时写在 {@code modules/animation.yml}）：最多 8 条轨道、单轨
 * 64 个关键帧、时长上限 1200 tick（60 秒）、同时最多 64 个播放句柄、单次粒子
 * 预设最多 256 个粒子点。</p>
 *
 * @param maxTracks            单条时间线最多轨道数（1..64）
 * @param maxKeyframesPerTrack 单条轨道最多关键帧数（1..512）
 * @param maxDurationTicks     单条时间线最长时长 tick（1..72000）
 * @param maxActivePlaybacks   同时活跃播放句柄上限（1..2048）
 * @param maxParticlesPerPlay  单次粒子预设解析允许的最大粒子数（1..4096）
 */
public record AnimationLimits(
        int maxTracks,
        int maxKeyframesPerTrack,
        long maxDurationTicks,
        int maxActivePlaybacks,
        int maxParticlesPerPlay
) {

    public static final int DEFAULT_MAX_TRACKS = 8;
    public static final int DEFAULT_MAX_KEYFRAMES_PER_TRACK = 64;
    public static final long DEFAULT_MAX_DURATION_TICKS = 1200L;
    public static final int DEFAULT_MAX_ACTIVE_PLAYBACKS = 64;
    public static final int DEFAULT_MAX_PARTICLES_PER_PLAY = 256;

    public AnimationLimits {
        if (maxTracks < 1 || maxTracks > 64) {
            throw new IllegalArgumentException("maxTracks must be in 1..64, got " + maxTracks);
        }
        if (maxKeyframesPerTrack < 1 || maxKeyframesPerTrack > 512) {
            throw new IllegalArgumentException(
                    "maxKeyframesPerTrack must be in 1..512, got " + maxKeyframesPerTrack);
        }
        if (maxDurationTicks < 1L || maxDurationTicks > 72000L) {
            throw new IllegalArgumentException(
                    "maxDurationTicks must be in 1..72000, got " + maxDurationTicks);
        }
        if (maxActivePlaybacks < 1 || maxActivePlaybacks > 2048) {
            throw new IllegalArgumentException(
                    "maxActivePlaybacks must be in 1..2048, got " + maxActivePlaybacks);
        }
        if (maxParticlesPerPlay < 1 || maxParticlesPerPlay > 4096) {
            throw new IllegalArgumentException(
                    "maxParticlesPerPlay must be in 1..4096, got " + maxParticlesPerPlay);
        }
    }

    /** 默认限额。 */
    public static AnimationLimits defaults() {
        return new AnimationLimits(
                DEFAULT_MAX_TRACKS,
                DEFAULT_MAX_KEYFRAMES_PER_TRACK,
                DEFAULT_MAX_DURATION_TICKS,
                DEFAULT_MAX_ACTIVE_PLAYBACKS,
                DEFAULT_MAX_PARTICLES_PER_PLAY);
    }
}
