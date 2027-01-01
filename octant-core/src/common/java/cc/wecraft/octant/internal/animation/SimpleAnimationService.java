package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationHandle;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationListener;
import cc.wecraft.octant.api.animation.AnimationSample;
import cc.wecraft.octant.api.animation.AnimationService;
import cc.wecraft.octant.api.animation.AnimationTrack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 服务端动画时间线默认实现：定义注册表、纯函数求值与基于 {@link OctantScheduler}
 * 的逐 tick 播放控制。
 *
 * <p>所有状态变更在实例锁内完成；监听器回调在锁外触发，避免回调中调用
 * {@code stop()}/{@code play()} 造成死锁或半更新状态。非循环时间线到达时长时
 * 先置为非活跃并从活跃表移除，再以 {@code finished=true} 的末帧回调监听器。</p>
 */
public final class SimpleAnimationService implements AnimationService {

    private final OctantScheduler scheduler;
    private final AnimationLimits limits;
    private final AnimationConflictPolicy conflictPolicy;
    private final Map<String, AnimationDefinition> definitions = new LinkedHashMap<>();
    private final Map<UUID, Playback> activeById = new LinkedHashMap<>();
    private final Map<String, Playback> activeByScope = new HashMap<>();

    public SimpleAnimationService(
            OctantScheduler scheduler,
            AnimationLimits limits,
            AnimationConflictPolicy conflictPolicy) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.conflictPolicy = Objects.requireNonNull(conflictPolicy, "conflictPolicy");
    }

    @Override
    public synchronized void register(AnimationDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        if (definition.tracks().size() > limits.maxTracks()) {
            throw new AnimationException("ANIMATION_LIMIT",
                    "时间线 " + definition.id() + " 轨道数 " + definition.tracks().size()
                            + " 超过模块上限 " + limits.maxTracks());
        }
        for (AnimationTrack track : definition.tracks()) {
            if (track.keyframes().size() > limits.maxKeyframesPerTrack()) {
                throw new AnimationException("ANIMATION_LIMIT",
                        "时间线 " + definition.id() + " 轨道 " + track.name()
                                + " 关键帧数 " + track.keyframes().size()
                                + " 超过模块上限 " + limits.maxKeyframesPerTrack());
            }
        }
        if (definition.durationTicks() > limits.maxDurationTicks()) {
            throw new AnimationException("ANIMATION_LIMIT",
                    "时间线 " + definition.id() + " 时长 " + definition.durationTicks()
                            + " tick 超过模块上限 " + limits.maxDurationTicks());
        }
        definitions.put(definition.id(), definition);
    }

    @Override
    public synchronized boolean unregister(String id) {
        String key = id == null ? "" : id.trim();
        if (key.isEmpty()) {
            return false;
        }
        boolean removed = definitions.remove(key) != null;
        if (removed) {
            List<Playback> matching = new ArrayList<>();
            for (Playback playback : activeById.values()) {
                if (playback.definitionId().equals(key)) {
                    matching.add(playback);
                }
            }
            for (Playback playback : matching) {
                playback.stop();
            }
        }
        return removed;
    }

    @Override
    public synchronized Optional<AnimationDefinition> find(String id) {
        String key = id == null ? "" : id.trim();
        return key.isEmpty() ? Optional.empty() : Optional.ofNullable(definitions.get(key));
    }

    @Override
    public synchronized Set<String> ids() {
        return Collections.unmodifiableSet(new TreeSet<>(definitions.keySet()));
    }

    @Override
    public AnimationSample evaluate(AnimationDefinition definition, long tick) {
        Objects.requireNonNull(definition, "definition");
        if (tick < 0L) {
            throw new AnimationException("ANIMATION_TICK",
                    "求值 tick 必须 >= 0，实际 " + tick);
        }
        return sample(definition, tick);
    }

    @Override
    public AnimationSample evaluate(String definitionId, long tick) {
        AnimationDefinition definition = find(definitionId).orElseThrow(() -> new AnimationException(
                "ANIMATION_UNKNOWN", "未知时间线：" + (definitionId == null ? "" : definitionId.trim())));
        return evaluate(definition, tick);
    }

    @Override
    public AnimationHandle play(String definitionId, String scopeKey) {
        AnimationDefinition definition = find(definitionId).orElseThrow(() -> new AnimationException(
                "ANIMATION_UNKNOWN", "未知时间线：" + (definitionId == null ? "" : definitionId.trim())));
        return playInternal(definition, scopeKey, definition.priority(), null);
    }

    @Override
    public AnimationHandle play(
            String definitionId,
            String scopeKey,
            int priority,
            AnimationListener listener) {
        AnimationDefinition definition = find(definitionId).orElseThrow(() -> new AnimationException(
                "ANIMATION_UNKNOWN", "未知时间线：" + (definitionId == null ? "" : definitionId.trim())));
        return playInternal(definition, scopeKey, priority, listener);
    }

    private AnimationHandle playInternal(
            AnimationDefinition definition,
            String scopeKey,
            int priority,
            AnimationListener listener) {
        String scope = scopeKey == null || scopeKey.isBlank() ? "global" : scopeKey.trim();
        Playback playback;
        AnimationSample initial;
        synchronized (this) {
            Playback existing = activeByScope.get(scope);
            if (existing != null && !existing.active()) {
                activeByScope.remove(scope);
                existing = null;
            }
            if (existing != null) {
                if (priority < existing.priority()) {
                    throw new AnimationException("ANIMATION_CONFLICT",
                            "作用域 " + scope + " 已有更高优先级播放 " + existing.definitionId()
                                    + "（priority=" + existing.priority() + "），拒绝 "
                                    + definition.id() + "（priority=" + priority + "）");
                }
                if (priority == existing.priority()
                        && conflictPolicy == AnimationConflictPolicy.IGNORE) {
                    throw new AnimationException("ANIMATION_CONFLICT",
                            "作用域 " + scope + " 已有同优先级播放 " + existing.definitionId()
                                    + "，conflict-policy=ignore 拒绝 " + definition.id());
                }
                existing.stop();
            }
            if (activeById.size() >= limits.maxActivePlaybacks()) {
                throw new AnimationException("ANIMATION_LIMIT",
                        "活跃播放数已达模块上限 " + limits.maxActivePlaybacks());
            }
            playback = new Playback(UUID.randomUUID(), definition, scope, priority, listener);
            activeById.put(playback.id(), playback);
            activeByScope.put(scope, playback);
            initial = sample(definition, 0L);
        }
        if (listener != null) {
            listener.onFrame(playback, initial);
        }
        synchronized (this) {
            if (playback.active()) {
                playback.task = scheduler.timer(1L, 1L, () -> tick(playback));
            }
        }
        return playback;
    }

    private void tick(Playback playback) {
        AnimationSample sample;
        AnimationListener listener;
        synchronized (this) {
            if (!playback.active()) {
                return;
            }
            playback.elapsed++;
            sample = sample(playback.definition, playback.elapsed);
            if (!playback.definition.loop() && playback.elapsed >= playback.definition.durationTicks()) {
                playback.active = false;
                activeById.remove(playback.id());
                if (activeByScope.get(playback.scopeKey()) == playback) {
                    activeByScope.remove(playback.scopeKey());
                }
                playback.cancelTask();
            }
            listener = playback.listener;
        }
        if (listener != null) {
            listener.onFrame(playback, sample);
        }
    }

    @Override
    public synchronized List<AnimationHandle> active() {
        return List.copyOf(new ArrayList<>(activeById.values()));
    }

    @Override
    public synchronized int stopAll() {
        List<Playback> copy = new ArrayList<>(activeById.values());
        int stopped = 0;
        for (Playback playback : copy) {
            if (playback.stop()) {
                stopped++;
            }
        }
        return stopped;
    }

    @Override
    public AnimationLimits limits() {
        return limits;
    }

    private static AnimationSample sample(AnimationDefinition definition, long tick) {
        long duration = definition.durationTicks();
        long normalized;
        boolean finished;
        if (definition.loop()) {
            normalized = tick % duration;
            finished = false;
        } else {
            normalized = Math.min(tick, duration);
            finished = tick >= duration;
        }
        Map<String, Double> values = new LinkedHashMap<>();
        for (AnimationTrack track : definition.tracks()) {
            values.put(track.name(), track.sample(normalized));
        }
        return new AnimationSample(definition.id(), normalized, finished, values);
    }

    private final class Playback implements AnimationHandle {

        private final UUID id;
        private final AnimationDefinition definition;
        private final String scopeKey;
        private final int priority;
        private final AnimationListener listener;
        private volatile boolean active = true;
        private volatile long elapsed;
        private OctantTask task;

        private Playback(
                UUID id,
                AnimationDefinition definition,
                String scopeKey,
                int priority,
                AnimationListener listener) {
            this.id = id;
            this.definition = definition;
            this.scopeKey = scopeKey;
            this.priority = priority;
            this.listener = listener;
        }

        @Override
        public UUID id() {
            return id;
        }

        @Override
        public String definitionId() {
            return definition.id();
        }

        @Override
        public String scopeKey() {
            return scopeKey;
        }

        @Override
        public int priority() {
            return priority;
        }

        @Override
        public long elapsedTicks() {
            return elapsed;
        }

        @Override
        public boolean active() {
            return active;
        }

        @Override
        public boolean stop() {
            synchronized (SimpleAnimationService.this) {
                if (!active) {
                    return false;
                }
                active = false;
                activeById.remove(id);
                if (activeByScope.get(scopeKey) == this) {
                    activeByScope.remove(scopeKey);
                }
                cancelTask();
                return true;
            }
        }

        private void cancelTask() {
            OctantTask current = task;
            task = null;
            if (current != null) {
                current.cancel();
            }
        }
    }
}
