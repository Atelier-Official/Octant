package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationSample;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间线值对象、缓动公式、轨道采样与服务纯求值语义。
 */
class AnimationTimelineTest {

    @Test
    void easingFormulasAreExactAndClamped() {
        assertEquals(0.3D, Easing.LINEAR.apply(0.3D), 0.0D);
        assertEquals(0.0D, Easing.LINEAR.apply(-1.0D), 0.0D);
        assertEquals(1.0D, Easing.LINEAR.apply(2.0D), 0.0D);
        assertEquals(0.0D, Easing.LINEAR.apply(Double.NaN), 0.0D);
        assertEquals(0.0D, Easing.STEP.apply(0.999D), 0.0D);
        assertEquals(1.0D, Easing.STEP.apply(1.0D), 0.0D);
        assertEquals(0.25D, Easing.EASE_IN.apply(0.5D), 0.0D);
        assertEquals(0.75D, Easing.EASE_OUT.apply(0.5D), 0.0D);
        assertEquals(0.125D, Easing.EASE_IN_OUT.apply(0.25D), 0.0D);
        assertEquals(0.5D, Easing.EASE_IN_OUT.apply(0.5D), 0.0D);
        assertEquals(0.875D, Easing.EASE_IN_OUT.apply(0.75D), 0.0D);
    }

    @Test
    void easingParseAcceptsDocumentedKeysAndRejectsUnknown() {
        assertEquals(Easing.LINEAR, Easing.parse(" LINEAR "));
        assertEquals(Easing.EASE_IN_OUT, Easing.parse("ease_in_out"));
        assertEquals(Easing.EASE_OUT, Easing.parse("Ease-Out"));
        assertEquals("ease-in-out", Easing.EASE_IN_OUT.key());
        assertThrows(IllegalArgumentException.class, () -> Easing.parse(""));
        assertThrows(IllegalArgumentException.class, () -> Easing.parse("bounce"));
    }

    @Test
    void trackSamplesBeforeAtAndAfterKeyframesWithDestinationEasing() {
        AnimationTrack track = new AnimationTrack("radius", List.of(
                new AnimationKeyframe(0L, 0.5D),
                new AnimationKeyframe(10L, 1.5D, Easing.EASE_IN),
                new AnimationKeyframe(20L, 2.5D, Easing.EASE_OUT)));
        assertEquals(0.5D, track.sample(0L), 0.0D);
        assertEquals(0.5D, track.sample(-5L), 0.0D);
        assertEquals(0.75D, track.sample(5L), 1.0e-9D);
        assertEquals(1.5D, track.sample(10L), 0.0D);
        assertEquals(2.25D, track.sample(15L), 1.0e-9D);
        assertEquals(2.5D, track.sample(20L), 0.0D);
        assertEquals(2.5D, track.sample(999L), 0.0D);
        assertEquals(0L, track.startTick());
        assertEquals(20L, track.endTick());
    }

    @Test
    void stepEasingHoldsPreviousValueUntilDestinationTick() {
        AnimationTrack track = new AnimationTrack("fade", List.of(
                new AnimationKeyframe(0L, 1.0D),
                new AnimationKeyframe(10L, 0.0D, Easing.STEP)));
        assertEquals(1.0D, track.sample(9L), 0.0D);
        assertEquals(0.0D, track.sample(10L), 0.0D);
        assertEquals(0.0D, track.sample(11L), 0.0D);
    }

    @Test
    void singleKeyframeTrackIsConstant() {
        AnimationTrack track = new AnimationTrack("alpha", List.of(new AnimationKeyframe(4L, 3.5D)));
        assertEquals(3.5D, track.sample(0L), 0.0D);
        assertEquals(3.5D, track.sample(4L), 0.0D);
        assertEquals(3.5D, track.sample(50L), 0.0D);
    }

    @Test
    void invalidTrackAndKeyframeInputsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AnimationKeyframe(-1L, 1.0D));
        assertThrows(IllegalArgumentException.class, () -> new AnimationKeyframe(0L, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new AnimationKeyframe(0L, Double.POSITIVE_INFINITY));
        assertThrows(NullPointerException.class, () -> new AnimationKeyframe(0L, 1.0D, null));
        assertThrows(IllegalArgumentException.class, () -> new AnimationTrack("Bad Name", List.of(new AnimationKeyframe(0L, 1.0D))));
        assertThrows(IllegalArgumentException.class, () -> new AnimationTrack("ok", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AnimationTrack("ok", List.of(
                new AnimationKeyframe(5L, 1.0D), new AnimationKeyframe(5L, 2.0D))));
        assertThrows(IllegalArgumentException.class, () -> new AnimationTrack("ok", List.of(
                new AnimationKeyframe(5L, 1.0D), new AnimationKeyframe(4L, 2.0D))));
    }

    @Test
    void definitionValidatesIdentityDurationTracksAndBounds() {
        AnimationTrack track = new AnimationTrack("radius", List.of(
                new AnimationKeyframe(0L, 0.0D), new AnimationKeyframe(10L, 1.0D)));
        AnimationDefinition definition = new AnimationDefinition("octant:demo_cast", 10L, false, 5, List.of(track));
        assertEquals("octant:demo_cast", definition.id());
        assertTrue(definition.track("radius").isPresent());
        assertFalse(definition.track("missing").isPresent());

        assertTrue(AnimationDefinition.isValidId("octant:demo_cast"));
        assertFalse(AnimationDefinition.isValidId("demo_cast"));
        assertFalse(AnimationDefinition.isValidId("octant:Bad"));
        assertFalse(AnimationDefinition.isValidId("octant:a:b"));
        assertThrows(IllegalArgumentException.class, () -> new AnimationDefinition("demo", 10L, false, 0, List.of(track)));
        assertThrows(IllegalArgumentException.class, () -> new AnimationDefinition("octant:demo", 0L, false, 0, List.of(track)));
        assertThrows(IllegalArgumentException.class, () -> new AnimationDefinition("octant:demo", 10L, false, 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AnimationDefinition("octant:demo", 10L, false, 0,
                List.of(track, new AnimationTrack("radius", List.of(new AnimationKeyframe(0L, 1.0D))))));
        assertThrows(IllegalArgumentException.class, () -> new AnimationDefinition("octant:demo", 9L, false, 0, List.of(track)));
    }

    @Test
    void evaluateClampsNonLoopAndWrapsLoop() {
        ManualScheduler scheduler = new ManualScheduler();
        SimpleAnimationService service = new SimpleAnimationService(
                scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        AnimationDefinition cast = new AnimationDefinition("octant:cast", 20L, false, 10, List.of(
                new AnimationTrack("radius", List.of(
                        new AnimationKeyframe(0L, 0.5D),
                        new AnimationKeyframe(10L, 1.5D, Easing.EASE_IN),
                        new AnimationKeyframe(20L, 2.5D, Easing.EASE_OUT))),
                new AnimationTrack("glow", List.of(
                        new AnimationKeyframe(0L, 0.0D),
                        new AnimationKeyframe(20L, 10.0D, Easing.EASE_IN_OUT)))));
        service.register(cast);

        AnimationSample start = service.evaluate("octant:cast", 0L);
        assertEquals(0L, start.tick());
        assertFalse(start.finished());
        assertEquals(0.5D, start.values().get("radius"), 0.0D);
        assertEquals(0.0D, start.values().get("glow"), 0.0D);

        AnimationSample mid = service.evaluate("octant:cast", 5L);
        assertEquals(0.75D, mid.values().get("radius"), 1.0e-9D);
        assertEquals(1.25D, mid.values().get("glow"), 1.0e-9D);

        AnimationSample atTen = service.evaluate("octant:cast", 10L);
        assertEquals(1.5D, atTen.values().get("radius"), 0.0D);
        assertEquals(5.0D, atTen.values().get("glow"), 1.0e-9D);

        AnimationSample atFifteen = service.evaluate("octant:cast", 15L);
        assertEquals(2.25D, atFifteen.values().get("radius"), 1.0e-9D);

        AnimationSample end = service.evaluate("octant:cast", 20L);
        assertEquals(20L, end.tick());
        assertTrue(end.finished());
        assertEquals(2.5D, end.values().get("radius"), 0.0D);
        assertEquals(10.0D, end.values().get("glow"), 1.0e-9D);

        AnimationSample beyond = service.evaluate("octant:cast", 99L);
        assertEquals(20L, beyond.tick());
        assertTrue(beyond.finished());
        assertEquals(2.5D, beyond.values().get("radius"), 0.0D);

        AnimationDefinition pulse = new AnimationDefinition("octant:pulse", 10L, true, 0, List.of(
                new AnimationTrack("scale", List.of(
                        new AnimationKeyframe(0L, 1.0D),
                        new AnimationKeyframe(10L, 2.0D)))));
        service.register(pulse);
        AnimationSample loopMid = service.evaluate("octant:pulse", 15L);
        assertEquals(5L, loopMid.tick());
        assertFalse(loopMid.finished());
        assertEquals(1.5D, loopMid.values().get("scale"), 1.0e-9D);
        AnimationSample loopWrap = service.evaluate("octant:pulse", 20L);
        assertEquals(0L, loopWrap.tick());
        assertFalse(loopWrap.finished());
        assertEquals(1.0D, loopWrap.values().get("scale"), 0.0D);
    }

    @Test
    void evaluateRejectsNegativeTickAndUnknownDefinition() {
        SimpleAnimationService service = new SimpleAnimationService(
                new ManualScheduler(), AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
        AnimationDefinition definition = new AnimationDefinition("octant:one", 5L, false, 0, List.of(
                new AnimationTrack("x", List.of(new AnimationKeyframe(0L, 1.0D)))));
        AnimationException negative = assertThrows(AnimationException.class,
                () -> service.evaluate(definition, -1L));
        assertEquals("ANIMATION_TICK", negative.code());
        AnimationException unknown = assertThrows(AnimationException.class,
                () -> service.evaluate("octant:missing", 0L));
        assertEquals("ANIMATION_UNKNOWN", unknown.code());
        assertEquals("ANIMATION_UNKNOWN: 未知时间线：octant:missing", unknown.format());
    }
}
