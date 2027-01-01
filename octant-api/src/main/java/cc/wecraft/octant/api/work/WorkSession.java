package cc.wecraft.octant.api.work;

import java.util.Objects;
import java.util.UUID;

/**
 * 读条会话的只读快照。
 *
 * <p>对外只给快照，不暴露可变对象；{@code elapsedTicks} 与 {@code state} 在
 * 每次查询时重新取值，业务拿到的实例不会随时间变化。</p>
 *
 * @param id              会话 ID
 * @param spec            原始请求
 * @param state           当前状态
 * @param elapsedTicks    已推进的 tick 数；终态时等于或超过时长
 * @param startedAtMillis 开始时刻（毫秒）
 */
public record WorkSession(UUID id, WorkSpec spec, WorkState state,
                          int elapsedTicks, long startedAtMillis) {

    public WorkSession {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(state, "state");
    }

    /** 0–1 的进度；终态统一为 1。 */
    public double progress() {
        if (state != WorkState.RUNNING) {
            return 1.0;
        }
        return Math.min(1.0, (double) elapsedTicks / spec.durationTicks());
    }

    public boolean running() {
        return state == WorkState.RUNNING;
    }

    public int remainingTicks() {
        return Math.max(0, spec.durationTicks() - elapsedTicks);
    }
}
