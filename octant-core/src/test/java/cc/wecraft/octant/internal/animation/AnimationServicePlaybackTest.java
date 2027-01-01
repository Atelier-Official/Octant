package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationHandle;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationSample;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间线注册限额、播放生命周期、冲突策略、循环与停止语义。
 */
class AnimationServicePlaybackTest {

    private static AnimationDefinition definition(String id, long duration, boolean loop, int priority) {
        return new AnimationDefinition(id, duration, loop, priority, List.of(
                new AnimationTrack("radius", List.of(
                        new AnimationKeyframe(0L, 0.5D),
                        new AnimationKeyframe(duration, 2.0D, Easing.EASE_OUT)))));
    }

    private static SimpleAnimationService service(ManualScheduler scheduler, AnimationLimits limits,
                                                  AnimationConflictPolicy policy) {
        return new SimpleAnimationService(scheduler, limits, policy);
    }

    private record Frame(boolean active, long elapsed, long tick, boolean finished, double value) {
    }

    @Test
    void playbackEmitsInitialFrameThenEveryTickUntilFinished() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService service = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        service.register(definition("octant:pulse3", 3L, false, 10));
        List<Frame> frames = new ArrayList<>();
        AnimationHandle handle = service.play("octant:pulse3", "player:one", 10, (current, sample) ->
                frames.add(new Frame(current.active(), current.elapsedTicks(), sample.tick(),
                        sample.finished(), sample.values().get("radius"))));

        assertNotNull(handle.id());
        assertEquals("octant:pulse3", handle.definitionId());
        assertEquals("player:one", handle.scopeKey());
        assertEquals(10, handle.priority());
        assertEquals(0L, handle.elapsedTicks());
        assertTrue(handle.active());
        assertEquals(1, frames.size());
        assertEquals(new Frame(true, 0L, 0L, false, 0.5D), frames.get(0));
        assertEquals(1, service.active().size());
        assertEquals(1, scheduler.pendingTasks());

        scheduler.advance(1L);
        assertEquals(2, frames.size());
        assertTrue(frames.get(1).active());
        assertEquals(1L, frames.get(1).elapsed());
        assertEquals(1L, frames.get(1).tick());
        assertFalse(frames.get(1).finished());
        assertEquals(0.5D + 1.5D * (5.0D / 9.0D), frames.get(1).value(), 1.0e-9D);

        scheduler.advance(1L);
        assertEquals(3, frames.size());
        assertEquals(2L, frames.get(2).elapsed());
        assertEquals(0.5D + 1.5D * (8.0D / 9.0D), frames.get(2).value(), 1.0e-9D);

        scheduler.advance(1L);
        assertEquals(4, frames.size());
        Frame last = frames.get(3);
        assertFalse(last.active());
        assertTrue(handle.active() == false);
        assertEquals(3L, last.elapsed());
        assertEquals(3L, last.tick());
        assertTrue(last.finished());
        assertEquals(2.0D, last.value(), 0.0D);
        assertEquals(3L, handle.elapsedTicks());
        assertFalse(handle.active());
        assertFalse(handle.stop());
        assertTrue(service.active().isEmpty());
        assertEquals(0, scheduler.pendingTasks());

        scheduler.advance(5L);
        assertEquals(4, frames.size());
    }

    @Test
    void stopIsIdempotentAndCancelsScheduledTask() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService service = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        service.register(definition("octant:long", 20L, false, 0));
        List<Long> ticks = new ArrayList<>();
        AnimationHandle handle = service.play("octant:long", "scope", 0, (current, sample) -> ticks.add(sample.tick()));
        assertEquals(List.of(0L), ticks);
        scheduler.advance(2L);
        assertEquals(List.of(0L, 1L, 2L), ticks);
        assertTrue(handle.stop());
        assertFalse(handle.stop());
        assertFalse(handle.active());
        assertTrue(service.active().isEmpty());
        assertEquals(0, scheduler.pendingTasks());
        scheduler.advance(5L);
        assertEquals(List.of(0L, 1L, 2L), ticks);
    }

    @Test
    void loopPlaybackWrapsSampleTickAndRunsUntilStopped() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService service = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        AnimationDefinition loop = new AnimationDefinition("octant:pulse", 4L, true, 0, List.of(
                new AnimationTrack("scale", List.of(
                        new AnimationKeyframe(0L, 1.0D),
                        new AnimationKeyframe(4L, 2.0D)))));
        service.register(loop);
        List<Long> sampleTicks = new ArrayList<>();
        AnimationHandle handle = service.play("octant:pulse", "loop-scope", 0,
                (current, sample) -> {
                    assertFalse(sample.finished());
                    sampleTicks.add(sample.tick());
                });
        scheduler.advance(8L);
        assertEquals(List.of(0L, 1L, 2L, 3L, 0L, 1L, 2L, 3L, 0L), sampleTicks);
        assertTrue(handle.active());
        assertEquals(8L, handle.elapsedTicks());
        assertEquals(1, service.active().size());
        assertTrue(handle.stop());
        scheduler.advance(4L);
        assertEquals(9, sampleTicks.size());
        assertTrue(service.active().isEmpty());
    }

    @Test
    void lowerPriorityIsRejectedAndHigherPriorityPreempts() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService service = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        service.register(definition("octant:low", 10L, false, 5));
        service.register(definition("octant:high", 10L, false, 9));

        AnimationHandle first = service.play("octant:low", "player:a", 5, null);
        AnimationException rejected = assertThrows(AnimationException.class,
                () -> service.play("octant:low", "player:a", 4, null));
        assertEquals("ANIMATION_CONFLICT", rejected.code());
        assertTrue(first.active());

        AnimationHandle second = service.play("octant:high", "player:a", 6, null);
        assertFalse(first.active());
        assertFalse(first.stop());
        assertTrue(second.active());
        assertEquals(1, service.active().size());

        AnimationHandle otherScope = service.play("octant:low", "player:b", 1, null);
        assertTrue(otherScope.active());
        assertEquals(2, service.active().size());
        assertEquals(2, service.stopAll());
        assertEquals(0, service.stopAll());
    }

    @Test
    void equalPriorityFollowsConflictPolicy() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService replace = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        replace.register(definition("octant:a", 10L, false, 5));
        AnimationHandle first = replace.play("octant:a", "scope", 5, null);
        AnimationHandle second = replace.play("octant:a", "scope", 5, null);
        assertFalse(first.active());
        assertTrue(second.active());

        SimpleAnimationService ignore = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.IGNORE);
        ignore.register(definition("octant:a", 10L, false, 5));
        AnimationHandle kept = ignore.play("octant:a", "scope", 5, null);
        AnimationException rejected = assertThrows(AnimationException.class,
                () -> ignore.play("octant:a", "scope", 5, null));
        assertEquals("ANIMATION_CONFLICT", rejected.code());
        assertTrue(kept.active());
        AnimationHandle higher = ignore.play("octant:a", "scope", 6, null);
        assertFalse(kept.active());
        assertTrue(higher.active());
    }

    @Test
    void activePlaybackLimitIsEnforcedButSameScopePreemptStillWorks() {
        ManualScheduler scheduler = new ManualScheduler();
        AnimationLimits limits = new AnimationLimits(8, 64, 1200L, 1, 256);
        SimpleAnimationService service = service(scheduler, limits, AnimationConflictPolicy.REPLACE);
        service.register(definition("octant:a", 10L, false, 5));
        AnimationHandle first = service.play("octant:a", "scope-a", 5, null);
        AnimationException limit = assertThrows(AnimationException.class,
                () -> service.play("octant:a", "scope-b", 5, null));
        assertEquals("ANIMATION_LIMIT", limit.code());
        assertTrue(first.active());

        AnimationHandle preempt = service.play("octant:a", "scope-a", 6, null);
        assertFalse(first.active());
        assertTrue(preempt.active());
        assertEquals(1, service.active().size());
        assertTrue(preempt.stop());
        AnimationHandle next = service.play("octant:a", "scope-b", 5, null);
        assertTrue(next.active());
    }

    @Test
    void defaultPriorityAndBlankScopeAreNormalized() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService service = service(scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        service.register(definition("octant:default_p", 10L, false, 7));
        AnimationHandle handle = service.play("octant:default_p", "   ");
        assertEquals("global", handle.scopeKey());
        assertEquals(7, handle.priority());
        AnimationException unknown = assertThrows(AnimationException.class,
                () -> service.play("octant:missing", "scope"));
        assertEquals("ANIMATION_UNKNOWN", unknown.code());
        assertTrue(handle.stop());
    }

    @Test
    void registerReplacesAndUnregisterStopsReferencingPlaybacks() {
        ManualScheduler scheduler = new ManualScheduler();
        AnimationLimits limits = new AnimationLimits(1, 2, 5L, 4, 32);
        SimpleAnimationService service = service(scheduler, limits, AnimationConflictPolicy.REPLACE);

        AnimationDefinition twoTracks = new AnimationDefinition("octant:two", 5L, false, 0, List.of(
                new AnimationTrack("a", List.of(new AnimationKeyframe(0L, 1.0D))),
                new AnimationTrack("b", List.of(new AnimationKeyframe(0L, 1.0D)))));
        assertEquals("ANIMATION_LIMIT", assertThrows(AnimationException.class,
                () -> service.register(twoTracks)).code());

        AnimationDefinition threeFrames = new AnimationDefinition("octant:frames", 5L, false, 0, List.of(
                new AnimationTrack("a", List.of(
                        new AnimationKeyframe(0L, 0.0D),
                        new AnimationKeyframe(1L, 1.0D),
                        new AnimationKeyframe(2L, 2.0D)))));
        assertEquals("ANIMATION_LIMIT", assertThrows(AnimationException.class,
                () -> service.register(threeFrames)).code());

        AnimationDefinition tooLong = new AnimationDefinition("octant:long5", 6L, false, 0, List.of(
                new AnimationTrack("a", List.of(new AnimationKeyframe(0L, 1.0D)))));
        assertEquals("ANIMATION_LIMIT", assertThrows(AnimationException.class,
                () -> service.register(tooLong)).code());

        service.register(definition("octant:ok", 5L, false, 0));
        service.register(definition("octant:ok", 4L, false, 2));
        assertEquals(4L, service.find("octant:ok").orElseThrow().durationTicks());
        assertEquals(1, service.ids().size());

        AnimationHandle handle = service.play("octant:ok", "scope", 2, null);
        assertTrue(handle.active());
        assertTrue(service.unregister("octant:ok"));
        assertFalse(handle.active());
        assertTrue(service.active().isEmpty());
        assertTrue(service.ids().isEmpty());
        assertFalse(service.unregister("octant:ok"));
        assertFalse(service.unregister(null));
        assertTrue(service.find(null).isEmpty());
        assertTrue(service.find("  ").isEmpty());
    }
}
