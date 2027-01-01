package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.craft.CraftQuote;
import cc.wecraft.octant.api.craft.CraftSession;
import cc.wecraft.octant.api.craft.CraftSessionState;

import java.util.UUID;

/** 可变会话的内部实现，对外只暴露 CraftSession 只读接口。 */
final class SimpleCraftSession implements CraftSession {

    private final UUID id;
    private final CraftQuote quote;
    private final long startedAtMillis;
    private final long readyAtMillis;
    private volatile CraftSessionState state = CraftSessionState.RUNNING;
    private volatile String quality = "";
    private volatile String failure = "";
    private volatile double terminalProgress;
    private volatile OctantTask task;

    SimpleCraftSession(UUID id, CraftQuote quote, long startedAtMillis) {
        this.id = id;
        this.quote = quote;
        this.startedAtMillis = startedAtMillis;
        this.readyAtMillis = startedAtMillis + quote.durationTicks() * 50L;
    }

    @Override
    public UUID id() {
        return id;
    }

    @Override
    public CraftQuote quote() {
        return quote;
    }

    @Override
    public CraftSessionState state() {
        return state;
    }

    @Override
    public double progress() {
        if (state.terminal()) {
            return terminalProgress;
        }
        return currentProgress();
    }

    @Override
    public String quality() {
        return quality;
    }

    @Override
    public String failure() {
        return failure;
    }

    long readyAtMillis() {
        return readyAtMillis;
    }

    void attach(OctantTask value) {
        task = value;
    }

    void finish(CraftSessionState newState, String rolledQuality, String failureMessage) {
        terminalProgress = currentProgress();
        quality = rolledQuality == null ? "" : rolledQuality;
        failure = failureMessage == null ? "" : failureMessage;
        state = newState;
        OctantTask current = task;
        if (current != null) {
            current.cancel();
        }
    }

    private double currentProgress() {
        if (state == CraftSessionState.COMPLETED) {
            return 1.0;
        }
        long duration = quote.durationTicks();
        if (duration == 0) {
            return 1.0;
        }
        double elapsed = System.currentTimeMillis() - startedAtMillis;
        return Math.max(0.0, Math.min(1.0, elapsed / (duration * 50.0)));
    }
}
