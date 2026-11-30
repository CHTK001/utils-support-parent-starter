package com.chua.common.support.lang.cmd;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * 有界行缓冲：同时保留输出的头部与尾部，中间部分只计数不保留。
 *
 * <p>会话输出的主要消费方式是实时推送（见 {@link CmdSession#onOutput(java.util.function.Consumer)}），
 * 本类只负责「事后回放」。长时间运行的命令可能产生无限输出，因此缓冲必须有界：
 * 前 {@code headLimit} 行与后 {@code tailLimit} 行会被保留，中间被丢弃的行只体现在
 * {@link #size()} 与 {@link #truncated()} 上，调用方据此判断回放是否完整。</p>
 *
 * <p>本类线程安全，可被多个读取线程并发访问。</p>
 *
 * @author CH
 * @since 2026/11/30
 */
public final class CmdOutput {

    /**
     * 头部保留行数。
     */
    private final int headLimit;

    /**
     * 尾部保留行数。
     */
    private final int tailLimit;

    /**
     * 头部行。
     */
    private final List<String> head;

    /**
     * 尾部行（超出 tailLimit 时从队首淘汰）。
     */
    private final Deque<String> tail;

    /**
     * 已写入的总行数（含被丢弃的中间行）。
     */
    private long total;

    /**
     * 是否发生过中间行丢弃。
     */
    private boolean truncated;

    /**
     * 构造有界缓冲。
     *
     * @param headLimit 头部保留行数，不允许为负
     * @param tailLimit 尾部保留行数，不允许为负
     */
    public CmdOutput(int headLimit, int tailLimit) {
        if (headLimit < 0 || tailLimit < 0) {
            throw new IllegalArgumentException("Output limits must not be negative");
        }
        this.headLimit = headLimit;
        this.tailLimit = tailLimit;
        this.head = new ArrayList<>(Math.min(headLimit, 256));
        this.tail = new ArrayDeque<>(Math.min(tailLimit, 256));
    }

    /**
     * 追加一行输出。
     *
     * @param line 行内容，不允许为 {@code null}
     */
    public synchronized void append(String line) {
        Objects.requireNonNull(line, "Output line must not be null");
        total++;
        if (head.size() < headLimit) {
            head.add(line);
            return;
        }
        if (tailLimit == 0) {
            truncated = true;
            return;
        }
        tail.addLast(line);
        if (tail.size() > tailLimit) {
            tail.removeFirst();
            truncated = true;
        }
    }

    /**
     * 获取已写入的总行数。
     *
     * @return 总行数（含已被丢弃的中间行）
     */
    public synchronized long size() {
        return total;
    }

    /**
     * 回放内容是否被截断（中间行已丢弃）。
     *
     * @return 发生过丢弃返回 {@code true}
     */
    public synchronized boolean truncated() {
        return truncated;
    }

    /**
     * 获取当前保留的全部行（头部在前、尾部在后）。
     *
     * @return 不可变行列表
     */
    public synchronized List<String> lines() {
        if (head.isEmpty() && tail.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(head.size() + tail.size());
        result.addAll(head);
        result.addAll(tail);
        return Collections.unmodifiableList(result);
    }

    /**
     * 获取前 {@code n} 行（不越过已保留范围）。
     *
     * @param n 期望行数
     * @return 不可变行列表
     */
    public synchronized List<String> head(int n) {
        if (n <= 0 || head.isEmpty()) {
            return List.of();
        }
        return List.copyOf(head.subList(0, Math.min(n, head.size())));
    }

    /**
     * 获取后 {@code n} 行（不越过已保留范围）。
     *
     * @param n 期望行数
     * @return 不可变行列表
     */
    public synchronized List<String> tail(int n) {
        if (n <= 0 || tail.isEmpty()) {
            return List.of();
        }
        int skip = Math.max(0, tail.size() - n);
        List<String> result = new ArrayList<>(Math.min(n, tail.size()));
        int index = 0;
        for (String line : tail) {
            if (index++ >= skip) {
                result.add(line);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 将保留内容拼为文本，行之间以 {@code \n} 连接，末尾不含换行符。
     *
     * @return 回放文本
     */
    public synchronized String text() {
        List<String> lines = lines();
        if (lines.isEmpty()) {
            return "";
        }
        return String.join("\n", lines);
    }

    /**
     * 获取头部保留上限。
     *
     * @return 头部行数上限
     */
    public int headLimit() {
        return headLimit;
    }

    /**
     * 获取尾部保留上限。
     *
     * @return 尾部行数上限
     */
    public int tailLimit() {
        return tailLimit;
    }
}
