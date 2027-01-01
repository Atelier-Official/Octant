package cc.wecraft.octant.api.resourcepack;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 一个已构建资源包的只读句柄。
 *
 * <p>{@link #path()} 在失败时为 {@code null}；成功时指向最终 ZIP。
 * {@link #sha1()} 是 ZIP 文件字节的 SHA-1，可直接用于
 * {@code Player#setResourcePack(url, hash)} 或 HTTP 托管校验。</p>
 */
public record ResourcePackHandle(
        String id,
        Path path,
        String sha1,
        long size,
        ResourcePackStatus status,
        String message
) {

    public ResourcePackHandle {
        id = Objects.requireNonNullElse(id, "");
        sha1 = Objects.requireNonNullElse(sha1, "");
        status = Objects.requireNonNull(status, "status");
        message = Objects.requireNonNullElse(message, "");
    }

    public boolean successful() {
        return status == ResourcePackStatus.BUILT;
    }
}
