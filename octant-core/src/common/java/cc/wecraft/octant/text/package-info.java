/**
 * text 模块入口。
 *
 * <p>模块类只负责配置、生命周期与能力发布；解析器、占位符与降级实现都在
 * {@code cc.wecraft.octant.internal.text} 中。这样模块层不直接持有解析细节，
 * 关闭模块时也只影响 TextService 的实现选择，不影响内核。</p>
 */
package cc.wecraft.octant.text;
