/**
 * 物品来源抽象。
 *
 * <p>本包提供跨来源的稳定引用 {@link cc.wecraft.octant.api.item.ItemRef}、来源枚举
 * {@link cc.wecraft.octant.api.item.ItemSourceKind}、统一服务
 * {@link cc.wecraft.octant.api.item.ItemService} 与适配器
 * {@link cc.wecraft.octant.api.item.ItemSourceProvider}。</p>
 *
 * <p>契约层只以 {@code compileOnly} 方式依赖 Paper API：运行期由服务端提供，
 * 不会把服务端打进下游 jar。业务层仍应优先使用 {@code ItemRef}，只有在
 * 发放、扣除、菜单展示等确实需要 {@code ItemStack} 时才调用服务。</p>
 *
 * <p>原始物品堆工具 {@link cc.wecraft.octant.api.item.ItemStacks}、
 * {@link cc.wecraft.octant.api.item.Inventories} 与
 * {@link cc.wecraft.octant.api.item.ItemBuilder} 处理调用方自建的物品，
 * 不解析来源，也不访问 provider 注册表。</p>
 */
package cc.wecraft.octant.api.item;
