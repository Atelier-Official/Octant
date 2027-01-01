/**
 * UI 公开 API：菜单、会话与聊天输入。
 *
 * <p>刻意不暴露 Bukkit Inventory/ItemStack/Player：菜单图标用材质键描述，玩家用
 * UUID 标识。核心实现把这些值对象翻译成 Paper 容器；以后加 packet 后端或
 * 原版对话框时，API 不需要改签名。</p>
 *
 * <p>字符矩阵布局借鉴 YeeCore 的配置范式，点击节流与会话清理借鉴 Emaki 的
 * GuiSession 形态；实现与代码全部自研，不依赖任何参照库。</p>
 */
package cc.wecraft.octant.api.ui;
