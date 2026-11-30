package com.chua.common.support.lang.cmd;

/**
 * 会话输出的一行内容。
 *
 * <p>标准输出与标准错误共用同一个推送通道，通过 {@link #stderr()} 区分来源；
 * 两路输出不保证彼此的先后顺序，但同一路的行序严格递增。</p>
 *
 * @param seq    会话内的全局行序号，从 {@code 0} 开始单调递增
 * @param stderr 是否来自标准错误
 * @param text   行内容，不含行结束符
 * @author CH
 * @since 2026/11/30
 */
public record CmdOutputLine(long seq, boolean stderr, String text) {

    /**
     * 紧凑构造器：行内容不允许为 {@code null}。
     */
    public CmdOutputLine {
        if (text == null) {
            throw new IllegalArgumentException("Output line must not be null");
        }
    }
}
