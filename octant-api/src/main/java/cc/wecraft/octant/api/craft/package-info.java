/**
 * 炼制报价、配方、品质、会话与事务 journal 契约。
 *
 * <p>默认实现是主线程、内存态、单服务端事务；配方和会话不做崩溃恢复。业务可通过
 * CraftJournal 接入自己的仓储与经济事务，但不能把异步库存操作带入该接口。</p>
 */
package cc.wecraft.octant.api.craft;
