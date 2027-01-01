package cc.wecraft.octant.api.action;

import java.util.Set;

/**
 * 阶段元数据，供文档、编辑器和诊断命令展示。
 *
 * @param type               阶段类型
 * @param description        中文说明
 * @param threadModel        线程模型，目前固定为 {@code main}
 * @param requiredParameters 必填参数名
 */
public record StageDescriptor(
        String type,
        String description,
        String threadModel,
        Set<String> requiredParameters
) {

    public StageDescriptor {
        type = type == null ? "" : type.trim().toLowerCase();
        description = description == null ? "" : description;
        threadModel = threadModel == null || threadModel.isBlank() ? "main" : threadModel;
        requiredParameters = Set.copyOf(requiredParameters == null ? Set.of() : requiredParameters);
    }
}
