package com.chua.common.support.network.ip.pool;

import com.chua.common.support.network.net.NetUtils;

/**
 * 单条代理的校验结果。
 *
 * @param entry           被校验的条目
 * @param usable          是否可用（能转发请求到校验地址）
 * @param connectMillis   建立 TCP 连接耗时（毫秒）
 * @param totalMillis     整条校验总耗时（毫秒）
 * @param statusLine      对端返回的状态行（可用时非空）
 * @param reason          失败原因（可用时为空串）
 * @author CH
 * @since 4.0.0.51
 */
public record ProxyCheck(IpEntry entry, boolean usable, long connectMillis, long totalMillis,
                         String statusLine, String reason) {

    /**
     * 紧凑构造器：空值归一。
     */
    public ProxyCheck {
        if (statusLine == null) {
            statusLine = "";
        }
        if (reason == null) {
            reason = "";
        }
    }

    /**
     * 构造成功结果。
     *
     * @param entry         条目
     * @param connectMillis 连接耗时
     * @param totalMillis   总耗时
     * @param statusLine    状态行
     * @return 校验结果
     */
    public static ProxyCheck ok(IpEntry entry, long connectMillis, long totalMillis, String statusLine) {
        return new ProxyCheck(entry, true, connectMillis, totalMillis, statusLine, "");
    }

    /**
     * 构造失败结果。
     *
     * @param entry     条目
     * @param totalMillis 总耗时
     * @param reason    失败原因
     * @return 校验结果
     */
    public static ProxyCheck failed(IpEntry entry, long totalMillis, String reason) {
        return new ProxyCheck(entry, false, 0L, totalMillis, "", reason);
    }

    /**
     * 是否为 SOCKS5 条目（校验器暂不支持）。
     *
     * @return true 表示 SOCKS5
     */
    public boolean socks5() {
        return entry.isSocks5();
    }

    /**
     * 校验结果是否有效：可用、有对端响应、且耗时与条目均合法。
     *
     * <p>与 {@link #usable()} 的区别：{@code usable()} 只回答「代理能否转发」；
     * 本方法额外要求结果本身没有被污染（条目非空、耗时非负、可用时必有状态行），
     * 适合在把结果交给上层前做一次自检。</p>
     *
     * @return true 表示结果有效
     */
    public boolean valid() {
        if (entry == null || totalMillis < 0 || connectMillis < 0) {
            return false;
        }
        if (usable) {
            return !statusLine.isBlank() && NetUtils.isHttpSuccess(statusLine);
        }
        // 不可用时必须给出原因，否则无法排查
        return !reason.isBlank();
    }

    /**
     * 是否可用（语义同 {@link #usable()}，便于以 {@code isValid()} 风格调用）。
     *
     * @return true 表示代理能转发请求
     */
    public boolean isValid() {
        return valid();
    }
}
