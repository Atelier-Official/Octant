package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.EventSubscription;
import cc.wecraft.octant.api.OctantEvent;
import cc.wecraft.octant.api.OctantEventBus;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 同步事件总线默认实现。
 *
 * <p>CopyOnWriteArrayList 适合“监听少、派发多”的场景：派发时无需加锁，
 * 监听器注册/关闭时复制数组，避免遍历时并发修改。</p>
 */
public final class SimpleEventBus implements OctantEventBus {

    private final List<Registration> listeners = new CopyOnWriteArrayList<>();

    @Override
    public <T extends OctantEvent> EventSubscription listen(Class<T> type, Consumer<T> listener) {
        Registration registration = new Registration(type, listener);
        listeners.add(registration);
        return registration;
    }

    @Override
    public <T extends OctantEvent> T call(T event) {
        for (Registration registration : listeners) {
            if (registration.closed.get()) {
                continue;
            }
            if (!registration.type.isInstance(event)) {
                continue;
            }
            try {
                registration.invoke(event);
            } catch (Throwable error) {
                System.err.println("[Octant] event listener failed for "
                        + event.getClass().getName() + " -> " + error);
                error.printStackTrace(System.err);
            }
        }
        return event;
    }

    @Override
    public void unlisten(EventSubscription subscription) {
        if (subscription != null) {
            subscription.close();
        }
    }

    /**
     * 一个订阅同时是句柄；关闭时从列表移除，重复关闭幂等。
     */
    private final class Registration implements EventSubscription {

        private final Class<?> type;
        private final Consumer<Object> listener;
        private final AtomicBoolean closed = new AtomicBoolean();

        @SuppressWarnings("unchecked")
        private Registration(Class<?> type, Consumer<?> listener) {
            this.type = type;
            this.listener = (Consumer<Object>) listener;
        }

        private void invoke(OctantEvent event) {
            listener.accept(event);
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                listeners.remove(this);
            }
        }

        @Override
        public boolean isClosed() {
            return closed.get();
        }
    }
}
