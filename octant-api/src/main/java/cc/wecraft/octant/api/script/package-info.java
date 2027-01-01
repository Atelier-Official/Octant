/**
 * 受限条件/数值表达式引擎契约。
 *
 * <p>script 模块启用后注册 {@link cc.wecraft.octant.api.script.ExpressionEngine}
 * 并发布 {@link cc.wecraft.octant.api.Capability#SCRIPT}。引擎只做纯计算：
 * 不读文件、不做反射、不访问 Bukkit，变量值全部由调用方通过
 * {@link cc.wecraft.octant.api.script.ExpressionContext} 显式提供。</p>
 *
 * <p>支持的语法子集：</p>
 * <ul>
 *   <li>字面量：数字（如 {@code 0.35}）、单/双引号字符串、{@code true}/{@code false}；</li>
 *   <li>运算符：{@code ||}、{@code &&}、{@code !}（也可写 {@code or}/{@code and}/{@code not}）、
 *       {@code == != < <= > >=}、{@code + - * / %}、{@code -x} 与括号；</li>
 *   <li>变量：只能引用白名单（{@link cc.wecraft.octant.api.script.ExpressionEngine#variables()}）中的名字；</li>
 *   <li>函数：{@code min max abs round floor ceil clamp contains}。</li>
 * </ul>
 *
 * <p>安全边界：表达式必须通过白名单变量、长度、嵌套深度、单次求值步数与超时
 * 限制；不支持循环、赋值、随机数、正则、成员访问或任意脚本文件。</p>
 */
package cc.wecraft.octant.api.script;
