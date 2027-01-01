package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.cli.simulate.SimulationEngine;
import cc.wecraft.octant.cli.simulate.SimulationRequest;
import cc.wecraft.octant.cli.simulate.SimulationResult;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 测试夹具定位与临时工作区构造；不依赖测试进程工作目录。 */
final class TestSupport {

    private TestSupport() {
    }

    static Path examplesDir() {
        String property = System.getProperty("octant.examples");
        if (property != null && !property.isBlank()) {
            return Path.of(property);
        }
        Path candidate = Path.of("..", "examples");
        if (Files.isDirectory(candidate)) {
            return candidate.toAbsolutePath().normalize();
        }
        throw new IllegalStateException("找不到 examples 目录，请通过 -Doctant.examples=... 指定");
    }

    static Path cleanRoot() {
        return examplesDir().resolve("lint").resolve("clean");
    }

    static Path badRoot() {
        return examplesDir().resolve("lint").resolve("bad");
    }

    static Path referencePackRoot() {
        return examplesDir().resolve("reference-pack");
    }

    static OfflineWorkspace.Analysis analyzeClean() {
        Path root = cleanRoot();
        return OfflineWorkspace.analyze(root, "examples/lint/clean");
    }

    static OfflineWorkspace.Analysis analyzeBad() {
        Path root = badRoot();
        return OfflineWorkspace.analyze(root, "examples/lint/bad");
    }

    static SimpleParticlePresetService presetsOf(OfflineWorkspace.Analysis analysis) {
        return new SimpleParticlePresetService(
                analysis.configs().animationSettings().limits(),
                analysis.configs().animationSettings().presets());
    }

    static SimulationResult simulate(OfflineWorkspace.Analysis analysis, String skillId, SimulationRequest request) {
        ActionLine line = analysis.compiledSkills().get(skillId);
        assertNotNull(line, "技能未编译：" + skillId);
        return SimulationEngine.run(
                line, request, analysis.configs().scriptSettings(), presetsOf(analysis), analysis.animations());
    }

    /** 复制 clean 夹具的目录骨架与 modules 配置到临时根，供“仅警告”等测试修改。 */
    static Path copyClean(Path target) {
        copyTree(cleanRoot(), target);
        return target;
    }

    static Path copyTree(Path source, Path target) {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        return target;
    }

    /** 在临时根写入单技能文档（命名空间 test、文件名 scenario → ID test/scenario）并离线编译。 */
    static ActionLine compileScenario(Path tempRoot, String singleSkillYaml) {
        try {
            Files.createDirectories(tempRoot.resolve("modules"));
            Files.createDirectories(tempRoot.resolve("action").resolve("skills"));
            Files.copy(cleanRoot().resolve("modules").resolve("script.yml"),
                    tempRoot.resolve("modules").resolve("script.yml"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(tempRoot.resolve("action").resolve("skills").resolve("scenario.yml"),
                    "schema-version: 1\nmodule: action\nnamespace: test\n" + singleSkillYaml);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(tempRoot, tempRoot.toString());
        ActionLine line = analysis.compiledSkills().get("test/scenario");
        assertNotNull(line, "场景技能编译失败：" + analysis.report().formatText(false, "test"));
        return line;
    }

    static SimulationResult runScenario(Path tempRoot, String singleSkillYaml, SimulationRequest request) {
        try {
            Files.createDirectories(tempRoot.resolve("modules"));
            Files.createDirectories(tempRoot.resolve("action").resolve("skills"));
            Files.copy(cleanRoot().resolve("modules").resolve("script.yml"),
                    tempRoot.resolve("modules").resolve("script.yml"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(tempRoot.resolve("action").resolve("skills").resolve("scenario.yml"),
                    "schema-version: 1\nmodule: action\nnamespace: test\n" + singleSkillYaml);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(tempRoot, tempRoot.toString());
        return simulate(analysis, "test/scenario", request);
    }

    static List<SimulationResult.SimEvent> eventsOfType(SimulationResult result, String type) {
        return result.timeline().stream()
                .flatMap(sample -> sample.events().stream())
                .filter(event -> event.type().equals(type))
                .toList();
    }
}
