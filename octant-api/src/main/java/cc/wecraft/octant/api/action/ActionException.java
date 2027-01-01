package cc.wecraft.octant.api.action;

import java.util.ArrayList;
import java.util.List;

/**
 * 技能编译失败时抛出的受检异常携带体。
 *
 * <p>继承 {@link RuntimeException} 是为了让命令层和模块加载层不必层层声明；
 * 调用方仍应通过 {@link #diagnostics()} 把完整诊断展示给技能作者。</p>
 */
public final class ActionException extends RuntimeException {

    private final List<ActionDiagnostic> diagnostics;

    public ActionException(List<ActionDiagnostic> diagnostics) {
        super(summary(diagnostics));
        this.diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    public ActionException(ActionDiagnostic diagnostic) {
        this(List.of(diagnostic));
    }

    public List<ActionDiagnostic> diagnostics() {
        return diagnostics;
    }

    private static String summary(List<ActionDiagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return "action compile failed";
        }
        List<String> lines = new ArrayList<>();
        for (ActionDiagnostic diagnostic : diagnostics) {
            lines.add(diagnostic.format());
        }
        return String.join("\n", lines);
    }
}
