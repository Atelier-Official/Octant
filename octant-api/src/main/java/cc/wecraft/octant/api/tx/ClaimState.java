package cc.wecraft.octant.api.tx;

/** 幂等键的生命周期：先 claim，发奖完成后 markDone。 */
public enum ClaimState {

    /** 已被认领，尚未完成；过期后可被重新 claim。 */
    CLAIMED,

    /** 已完成，不再允许重复认领。 */
    DONE
}
