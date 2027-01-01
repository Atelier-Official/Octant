package cc.wecraft.octant.internal.datapack;

import cc.wecraft.octant.api.datapack.DataPackHandle;
import cc.wecraft.octant.api.datapack.DataPackStatus;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * 数据包句柄的默认实现。
 *
 * <p>{@code enabled} 由服务层注入查询函数，避免句柄反过来持有整个服务。</p>
 */
final class SimpleDataPackHandle implements DataPackHandle {

    private final String id;
    private final Path stagedPath;
    private final BooleanSupplier enabledLookup;
    private volatile Path installedPath;
    private volatile DataPackStatus status;
    private volatile String message;

    SimpleDataPackHandle(String id, Path stagedPath, BooleanSupplier enabledLookup) {
        this.id = Objects.requireNonNull(id, "id");
        this.stagedPath = Objects.requireNonNull(stagedPath, "stagedPath");
        this.enabledLookup = Objects.requireNonNull(enabledLookup, "enabledLookup");
        this.status = DataPackStatus.STAGED;
        this.message = "";
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Path stagedPath() {
        return stagedPath;
    }

    @Override
    public Path installedPath() {
        return installedPath;
    }

    @Override
    public DataPackStatus status() {
        return status;
    }

    @Override
    public boolean enabled() {
        return enabledLookup.getAsBoolean();
    }

    @Override
    public String message() {
        return message;
    }

    void installedPath(Path installedPath) {
        this.installedPath = installedPath;
    }

    void status(DataPackStatus status, String message) {
        this.status = Objects.requireNonNull(status, "status");
        this.message = Objects.requireNonNullElse(message, "");
    }
}
