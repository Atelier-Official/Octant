package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * animations/*.yml 加载：有效定义、命名空间补全、逐条失败隔离与严格校验。
 */
class AnimationYamlLoaderTest {

    @TempDir
    Path root;

    private static SimpleAnimationService service() {
        return new SimpleAnimationService(
                new ManualScheduler(), AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
    }

    private Path write(String name, String yaml) throws IOException {
        Path directory = root.resolve("animations");
        Files.createDirectories(directory);
        Path file = directory.resolve(name);
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void validFilesLoadWithNamespacesAndExactTracks() throws IOException {
        write("a.yml", """
                schema-version: 1
                module: animation
                animations:
                  cast_charge:
                    duration-ticks: 20
                    loop: false
                    priority: 10
                    tracks:
                      radius:
                        - tick: 0
                          value: 0.5
                          easing: linear
                        - tick: 10
                          value: 1.5
                          easing: ease_in
                        - tick: 20
                          value: 2.5
                          easing: ease-out
                      glow:
                        - { tick: 0, value: 0.0 }
                        - { tick: 20, value: 1.0, easing: ease-in-out }
                  octant:custom_pulse:
                    duration-ticks: 10
                    loop: true
                    tracks:
                      scale:
                        - { tick: 0, value: 1.0 }
                        - { tick: 10, value: 2.0 }
                """);
        SimpleAnimationService service = service();
        AnimationYamlLoader.LoadReport report = new AnimationYamlLoader(null).load(root.resolve("animations"), service);
        assertEquals(2, report.loaded());
        assertEquals(0, report.failed());
        assertTrue(report.messages().isEmpty(), report.messages().toString());
        assertEquals(2, service.ids().size());

        AnimationDefinition cast = service.find("octant:cast_charge").orElseThrow();
        assertEquals(20L, cast.durationTicks());
        assertFalse(cast.loop());
        assertEquals(10, cast.priority());
        AnimationTrack radius = cast.track("radius").orElseThrow();
        assertEquals(3, radius.keyframes().size());
        assertEquals(Easing.EASE_IN, radius.keyframes().get(1).easing());
        assertEquals(Easing.EASE_OUT, radius.keyframes().get(2).easing());
        assertEquals(Easing.LINEAR, cast.track("glow").orElseThrow().keyframes().get(0).easing());

        AnimationDefinition custom = service.find("octant:custom_pulse").orElseThrow();
        assertTrue(custom.loop());
        assertEquals(0, custom.priority());
        assertEquals(2.0D, custom.track("scale").orElseThrow().sample(10L), 0.0D);
    }

    @Test
    void invalidAnimationsAreIsolatedWithinFile() throws IOException {
        write("mixed.yml", """
                schema-version: 1
                module: animation
                animations:
                  good:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 0, value: 1.0 }
                  bad_easing:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 0, value: 1.0, easing: bounce }
                  bad_order:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 5, value: 1.0 }
                        - { tick: 5, value: 2.0 }
                  beyond_duration:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 11, value: 1.0 }
                  extra_key:
                    duration-ticks: 10
                    speed: 2
                    tracks:
                      x:
                        - { tick: 0, value: 1.0 }
                  bound_duration:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 0, value: 1.0 }
                        - { tick: 5, value: 2.0 }
                        - { tick: 6, value: 3.0 }
                """);
        SimpleAnimationService service = service();
        AnimationYamlLoader.LoadReport report = new AnimationYamlLoader(null).load(root.resolve("animations"), service);
        assertEquals(2, report.loaded());
        assertEquals(4, report.failed());
        assertTrue(service.find("octant:good").isPresent());
        assertTrue(service.find("octant:bound_duration").isPresent());
        assertEquals(4, report.messages().size());
        assertTrue(report.messages().stream().anyMatch(message -> message.contains("bad_easing")));
        assertTrue(report.messages().stream().anyMatch(message -> message.contains("bad_order")));
        assertTrue(report.messages().stream().anyMatch(message -> message.contains("beyond_duration")));
        assertTrue(report.messages().stream().anyMatch(message -> message.contains("extra_key")));
    }

    @Test
    void fileLevelErrorsSkipWholeFile() throws IOException {
        write("bad_schema.yml", """
                schema-version: 2
                module: animation
                animations:
                  x:
                    duration-ticks: 5
                    tracks:
                      a:
                        - { tick: 0, value: 1.0 }
                """);
        write("bad_module.yml", """
                schema-version: 1
                module: action
                animations:
                  x:
                    duration-ticks: 5
                    tracks:
                      a:
                        - { tick: 0, value: 1.0 }
                """);
        write("unknown_top.yml", """
                schema-version: 1
                module: animation
                extra: true
                animations:
                  x:
                    duration-ticks: 5
                    tracks:
                      a:
                        - { tick: 0, value: 1.0 }
                """);
        write("no_animations.yml", """
                schema-version: 1
                module: animation
                """);
        SimpleAnimationService service = service();
        AnimationYamlLoader.LoadReport report = new AnimationYamlLoader(null).load(root.resolve("animations"), service);
        assertEquals(0, report.loaded());
        assertEquals(4, report.failed());
        assertTrue(service.ids().isEmpty());
    }

    @Test
    void nonIntegerTickAndNonNumericValueAreRejected() throws IOException {
        write("bad_values.yml", """
                schema-version: 1
                module: animation
                animations:
                  fractional_tick:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 1.5, value: 1.0 }
                  text_value:
                    duration-ticks: 10
                    tracks:
                      x:
                        - { tick: 0, value: "high" }
                  fractional_duration:
                    duration-ticks: 2.5
                    tracks:
                      x:
                        - { tick: 0, value: 1.0 }
                """);
        SimpleAnimationService service = service();
        AnimationYamlLoader.LoadReport report = new AnimationYamlLoader(null).load(root.resolve("animations"), service);
        assertEquals(0, report.loaded());
        assertEquals(3, report.failed());
    }
}
