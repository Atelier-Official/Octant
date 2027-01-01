package cc.wecraft.octant.api.tx;

import java.util.Objects;

/**
 * 一条幂等记录。
 *
 * @param scope     作用域，例如 {@code craft-deliver}
 * @param key       业务键，例如会话 ID
 * @param state     当前状态
 * @param claimedAt 认领时间，epoch 毫秒
 * @param expiresAt 过期时间，epoch 毫秒；{@code DONE} 或永久记录时为 0
 */
public record Claim(String scope, String key, ClaimState state, long claimedAt, long expiresAt) {

    public Claim {
        scope = Objects.requireNonNull(scope, "scope");
        key = Objects.requireNonNull(key, "key");
        state = Objects.requireNonNull(state, "state");
    }

    public boolean expired(long nowMillis) {
        return state == ClaimState.CLAIMED && expiresAt > 0 && nowMillis >= expiresAt;
    }
}
