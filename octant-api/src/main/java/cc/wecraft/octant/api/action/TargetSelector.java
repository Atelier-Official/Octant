package cc.wecraft.octant.api.action;

import java.util.List;
import java.util.UUID;

/**
 * 目标选择器扩展点。
 *
 * <p>返回的 UUID 必须是执行时仍然存活的实体；模块实现会再做一次存活过滤。
 * 目前内置 self/nearby/ray/area/party，marker 留给后续版本。</p>
 */
public interface TargetSelector {

    /** 该选择器能处理的类型。 */
    String type();

    /** 解析目标。 */
    List<UUID> resolve(ActionContext context, ActionTarget target);
}
