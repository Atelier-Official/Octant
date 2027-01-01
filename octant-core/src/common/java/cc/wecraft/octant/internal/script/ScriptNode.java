package cc.wecraft.octant.internal.script;

/** 已编译的不可变表达式节点。 */
interface ScriptNode {

    /** 求值；返回 Double / Boolean / String / List。 */
    Object eval(EvalState state);

    /** 节点在源文本中的位置（1 起），用于错误定位。 */
    int position();
}
