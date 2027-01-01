package cc.wecraft.octant.api.resourcepack;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 资源包资产清单、校验与 contact sheet 预览服务。
 *
 * <p>v1 资产规范（{@code docs/42-视觉规范.md}）把“打包”扩展为可审查的资产管线：
 * 从 YAML 清单加载物品定义，按命名约定核对物品定义/模型/贴图，校验 PNG 尺寸、
 * 色彩类型、透明通道、单贴图上限、孤儿贴图与整包预算，并生成不依赖客户端、
 * 可离线打开的 HTML contact sheet。</p>
 *
 * <p>服务不修改资源包内容，也不自动下发资源包；它只读取 {@link ResourcePack}
 * 的内存文件树并给出报告/预览文件路径。默认实现登记在
 * {@code ResourcePackModule}，资源包模块启用时可通过服务注册表获取。</p>
 */
public interface ResourcePackAssetService {

    /**
     * 读取并校验 YAML 资产清单。
     *
     * <p>文件不存在或读取失败抛 {@link IOException}；YAML 语法或结构不符合
     * v1 清单规范抛 {@link IllegalArgumentException}（消息带字段路径）。</p>
     */
    AssetManifest loadManifest(Path yaml) throws IOException;

    /** 按 v1 规范校验清单与资源包内存文件树。 */
    AssetValidationReport validate(AssetManifest manifest, ResourcePack pack);

    /**
     * 生成自包含的 HTML contact sheet（内联 CSS 与 base64 贴图），并返回实际写出的
     * 绝对路径。即使校验未通过也会写出，以便美术/策划对照问题清单修改。
     */
    Path writeContactSheet(AssetManifest manifest, ResourcePack pack,
                           AssetValidationReport report, Path outputHtml) throws IOException;

    /** 当前生效的字节预算。 */
    AssetLimits limits();
}
