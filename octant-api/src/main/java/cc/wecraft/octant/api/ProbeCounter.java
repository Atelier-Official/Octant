package cc.wecraft.octant.api;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * P0 类共享探针：两个下游插件调用同一个静态计数器，验证它们是否共用
 * 同一份 Octant 类，而不是各自 shade 了一份。
 *
 * <p>判定方法：两个探针插件都 join Octant 的 classpath；如果共享成功，
 * 日志里的计数应连续递增（例如 alpha=1、beta=2）；如果各自带了一份
 * octant-api，则都会从 1 开始。</p>
 *
 * <p>这是验证用类型，P0 通过后应从公开 API 移除，避免下游误当业务计数器。</p>
 */
public final class ProbeCounter {

    /**
     * 原子计数，保证两个插件即使在不同线程启用也不会丢更新。
     */
    private static final AtomicInteger VALUE = new AtomicInteger();

    private ProbeCounter() {
    }

    /**
     * 自增并返回新值。
     */
    public static int increment() {
        return VALUE.incrementAndGet();
    }

    /**
     * 读取当前值，不改变状态。
     */
    public static int value() {
        return VALUE.get();
    }

    /**
     * 内核启用时归零，保证一次启动内的观测基线一致。
     */
    public static void reset() {
        VALUE.set(0);
    }
}
