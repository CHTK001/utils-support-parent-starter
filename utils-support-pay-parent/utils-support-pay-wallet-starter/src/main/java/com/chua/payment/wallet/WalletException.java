package com.chua.payment.wallet;

/**
 * 钱包业务异常：参数不合法、状态不允许、余额不足等。
 *
 * <p>宿主捕获后翻译成自己的业务错误（支付模块是 {@code PaymentException}），
 * 不要把本异常直接透到前端。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public class WalletException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * 构造钱包业务异常。
     *
     * @param message 可读原因
     */
    public WalletException(String message) {
        super(message);
    }

    /**
     * 构造带原因的钱包业务异常。
     *
     * @param message 可读原因
     * @param cause   原因
     */
    public WalletException(String message, Throwable cause) {
        super(message, cause);
    }
}
