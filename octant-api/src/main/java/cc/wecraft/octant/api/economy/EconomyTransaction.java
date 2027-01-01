package cc.wecraft.octant.api.economy;

/**
 * 一次经济操作的结果。
 *
 * <p>经济后端（Vault、PlayerPoints）各自返回 boolean 或厂商自己的响应对象，
 * 这里统一成不可变快照：调用方只需要看 {@link #success()}、余额与错误原因，
 * 不需要再分支处理厂商类型。失败时 {@link #balance()} 是操作后的实际余额
 * （后端未返回余额时填 {@link Double#NaN}）。</p>
 *
 * @param success  后端是否确认成功
 * @param provider 实际执行的后端 ID，例如 {@code vault}、{@code playerpoints}
 * @param currency 币种 ID；单币种后端固定为 {@code default}
 * @param amount   本次请求的金额
 * @param balance  操作后余额，未知时为 {@link Double#NaN}
 * @param error    失败原因，成功时为 {@code null}
 */
public record EconomyTransaction(
        boolean success,
        String provider,
        String currency,
        double amount,
        double balance,
        String error) {

    /** 成功结果；{@code balance} 未知时传 {@link Double#NaN}。 */
    public static EconomyTransaction ok(String provider, String currency,
                                        double amount, double balance) {
        return new EconomyTransaction(true, provider, currency, amount, balance, null);
    }

    /** 失败结果，不抛异常：余额不足、未安装后端、金额非法都走这里。 */
    public static EconomyTransaction fail(String provider, String currency,
                                          double amount, double balance, String error) {
        return new EconomyTransaction(false, provider, currency, amount, balance,
                error == null ? "unknown" : error);
    }
}
