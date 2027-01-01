package cc.wecraft.octant.api.resourcepack;

/**
 * 资产校验字节预算。
 *
 * @param maxTextureBytes 单张清单贴图允许的最大字节数，默认 64 KiB
 * @param maxPackBytes    整个资源包文件总字节预算，默认 8 MiB；达到 80% 警告，超过报错
 */
public record AssetLimits(long maxTextureBytes, long maxPackBytes) {

    /** 默认单张贴图上限：64 KiB。 */
    public static final long DEFAULT_MAX_TEXTURE_BYTES = 64L * 1024L;

    /** 默认整包上限：8 MiB。 */
    public static final long DEFAULT_MAX_PACK_BYTES = 8L * 1024L * 1024L;

    public AssetLimits {
        if (maxTextureBytes < 1) {
            throw new IllegalArgumentException("maxTextureBytes must be positive");
        }
        if (maxPackBytes < 1) {
            throw new IllegalArgumentException("maxPackBytes must be positive");
        }
    }

    /** v1 视觉规范默认预算。 */
    public static AssetLimits defaults() {
        return new AssetLimits(DEFAULT_MAX_TEXTURE_BYTES, DEFAULT_MAX_PACK_BYTES);
    }
}
