package cc.wecraft.octant.bench;

import java.nio.file.Path;
import java.util.Map;

/**
 * 一个可复现基准用例：{@link #setup(Path)} 只做一次性准备并返回带检查点的
 * 工作负载，{@link Workload#run(int)} 才进入计时区间。
 */
interface BenchCase {

    String name();

    String description();

    Workload setup(Path root);

    interface Workload {

        /** 夹具与语义检查点，进入报告顶层 checks；值必须可 JSON 序列化且有限。 */
        Map<String, Object> checks();

        /**
         * 连续执行 {@code iterations} 次操作，返回确定性校验和。
         * 同一用例每轮相同 iterations 的校验和必须一致，用于发现状态污染。
         */
        long run(int iterations);
    }
}
