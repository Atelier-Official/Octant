package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionCompiler;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionRunner;
import cc.wecraft.octant.api.action.ActionService;
import cc.wecraft.octant.api.action.StageRegistry;
import cc.wecraft.octant.api.action.TriggerRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** action 模块聚合实现。 */
public final class SimpleActionService implements ActionService {

    private final ActionCompilerSupport compiler;
    private final SimpleActionRunner runner;
    private final SimpleStageRegistry stages;
    private final SimpleTriggerRegistry triggers;
    private final Map<String, ActionLine> skills = new ConcurrentHashMap<>();
    private volatile Runnable reloadAction = () -> {
    };

    public SimpleActionService(
            ActionCompilerSupport compiler,
            SimpleActionRunner runner,
            SimpleStageRegistry stages,
            SimpleTriggerRegistry triggers) {
        this.compiler = compiler;
        this.runner = runner;
        this.stages = stages;
        this.triggers = triggers;
    }

    @Override
    public ActionCompiler compiler() {
        return compiler;
    }

    @Override
    public ActionRunner runner() {
        return runner;
    }

    @Override
    public StageRegistry stages() {
        return stages;
    }

    @Override
    public TriggerRegistry triggers() {
        return triggers;
    }

    @Override
    public void register(ActionLine line) {
        if (line != null) {
            skills.put(line.id(), line);
        }
    }

    @Override
    public Optional<ActionLine> find(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(skills.get(id));
    }

    @Override
    public List<ActionLine> all() {
        List<ActionLine> result = new ArrayList<>(skills.values());
        result.sort(Comparator.comparing(ActionLine::id));
        return List.copyOf(result);
    }

    @Override
    public void reload() {
        reloadAction.run();
    }

    public void setReloadAction(Runnable reloadAction) {
        this.reloadAction = reloadAction == null ? () -> {
        } : reloadAction;
    }

    /** 技能目录重载时原子替换，避免读到半套技能。 */
    public void replaceAll(List<ActionLine> lines) {
        skills.clear();
        if (lines != null) {
            for (ActionLine line : lines) {
                skills.put(line.id(), line);
            }
        }
    }
}
