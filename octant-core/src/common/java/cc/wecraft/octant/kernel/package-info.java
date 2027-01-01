/**
 * 内核模块实现，不属于下游公开 API。
 *
 * <p>负责把调度器、事件总线、就绪门接入服务表；下游只能依赖
 * {@code cc.wecraft.octant.api} 下的契约。</p>
 */
package cc.wecraft.octant.kernel;
