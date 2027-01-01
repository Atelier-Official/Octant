package cc.wecraft.octant.api.action;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次执行的即时结果。
 *
 * @param success    是否受理并走完同步部分
 * @param failure    失败分类；成功时为 {@link ActionFailure#NONE}
 * @param message    面向玩家的简短说明
 * @param hits       命中目标数
 * @param energyCost 本次实际扣除的能量
 * @param trace      执行轨迹，按阶段顺序记录；诊断命令会展示
 * @param scheduled  是否还有延迟/重复阶段在调度器里等待
 */
public record ActionResult(
        boolean success,
        ActionFailure failure,
        String message,
        int hits,
        int energyCost,
        List<String> trace,
        boolean scheduled
) {

    public ActionResult {
        failure = failure == null ? ActionFailure.NONE : failure;
        message = message == null ? "" : message;
        hits = Math.max(0, hits);
        energyCost = Math.max(0, energyCost);
        trace = List.copyOf(trace == null ? List.of() : trace);
    }

    public static ActionResult ok(int hits, List<String> trace, boolean scheduled) {
        return new ActionResult(true, ActionFailure.NONE, "", hits, 0, trace, scheduled);
    }

    public static ActionResult fail(ActionFailure failure, String message, List<String> trace) {
        return new ActionResult(false, failure, message, 0, 0, trace, false);
    }

    /** 追加一条轨迹，返回新的不可变结果。 */
    public ActionResult withTrace(String line) {
        List<String> copy = new ArrayList<>(trace);
        copy.add(line);
        return new ActionResult(success, failure, message, hits, energyCost, copy, scheduled);
    }
}
