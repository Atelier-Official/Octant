/**
 * 资源包与模型编号契约。
 *
 * <p>资源包负责客户端资源（模型、纹理、字体、语言），数据包负责服务端逻辑；
 * 两者独立构建、独立交付。{@code ItemModel} 是 1.21.4+ 的首选路径，
 * {@code ModelDataAllocator} 为仍使用 {@code custom_model_data} 的旧资源包保留
 * 稳定编号。</p>
 *
 * <p>v1 资产管线类型（{@code AssetManifest}/{@code AssetItem}/{@code AssetRarity}/
 * {@code ResourcePackAssetService} 等）提供清单、命名约定校验与离线 contact sheet 预览，
 * 规范与问题码见 {@code docs/42-视觉规范.md}。</p>
 */
package cc.wecraft.octant.api.resourcepack;
