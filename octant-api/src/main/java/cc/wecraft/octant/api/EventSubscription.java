package cc.wecraft.octant.api;

/**
 * 事件监听句柄。关闭后不再收到事件；重复关闭必须幂等。
 */
public interface EventSubscription {

    void close();

    boolean isClosed();
}
