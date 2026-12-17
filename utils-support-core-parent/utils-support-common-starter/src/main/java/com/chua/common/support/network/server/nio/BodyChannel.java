package com.chua.common.support.network.server.nio;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/**
 * 流式请求体通道：socket 读线程 {@link #offer} 字节，worker 线程通过 {@link #newStream()}
 * 消费；队列满时 {@code offer} 返回 false，调用方据此**摘除读兴趣**实现背压。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li><b>有界</b>：最多 {@code segmentCount} 段，每段由生产者按实际读到的字节切片；
 *       段数用尽即视为「消费者跟不上」，由调用方停止读 socket，而不是无限缓冲。</li>
 *   <li><b>一次性</b>：流只允许一个消费者线程读取（handler 所在 worker 线程）。</li>
 *   <li><b>可打断</b>：{@link #finish()} / {@link #fail(IOException)} 会 {@code unpark}
 *       等待中的消费者；服务器 {@code stop()} / 断链必须调用 {@link #fail}，否则 worker
 *       会永久 park。</li>
 *   <li><b>不持有连接</b>：本类不知道 channel/selector，摘挂 {@code OP_READ} 由调用方在
 *       与 {@code inWorker/readCleared} 相同的锁内完成。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class BodyChannel {

    /** 缓冲段队列（生产者与消费者各执一端，单生产单消费） */
    private final Deque<byte[]> queue = new ArrayDeque<>(8);
    /** 队列容量（段数） */
    private final int capacity;
    /** 生产者是否已投递完全部字节 */
    private volatile boolean finished;
    /** 供消费端观察的失败原因（断链/读超时/服务器停机） */
    private volatile IOException failure;
    /** 当前等待的消费者（仅一个） */
    private volatile Thread waiter;
    /** 关闭标志（幂等） */
    private final AtomicBoolean closed = new AtomicBoolean(false);
    /** 队列腾出空位时的回调（服务器用它挂回读兴趣；消费线程内调用） */
    private volatile Runnable onSpaceAvailable;

    /**
     * 设置「队列腾出空位」回调（服务器用于恢复 `OP_READ`）。
     *
     * @param callback 回调；null 表示清除
     */
    public void setOnSpaceAvailable(Runnable callback) {
        this.onSpaceAvailable = callback;
    }

    /**
     * 创建通道。
     *
     * @param segmentCount 队列容量（段数），至少 1
     */
    public BodyChannel(int segmentCount) {
        this.capacity = Math.max(1, segmentCount);
    }

    /**
     * 投递一段字节（读线程调用）。
     *
     * @param segment 字节段（调用方已按实际长度切好）
     * @return true 表示已入队；false 表示**队列已满**或通道已结束——调用方应停止读 socket
     */
    public boolean offer(byte[] segment) {
        if (segment == null || segment.length == 0) {
            return true;
        }
        if (finished || failure != null) {
            return false;
        }
        synchronized (queue) {
            if (queue.size() >= capacity) {
                return false;
            }
            queue.addLast(segment);
        }
        Thread w = waiter;
        if (w != null) {
            LockSupport.unpark(w);
        }
        return true;
    }

    /**
     * 标记生产者已投递完（读线程在请求体读完时调用）。
     */
    public void finish() {
        finished = true;
        Thread w = waiter;
        if (w != null) {
            LockSupport.unpark(w);
        }
    }

    /**
     * 标记失败（断链、读超时、服务器停机）。
     *
     * <p>必须调用，否则等待中的 worker 会一直 park。</p>
     *
     * @param cause 原因（为 null 时用通用原因）
     */
    public void fail(IOException cause) {
        if (failure == null) {
            failure = cause != null ? cause : new IOException("请求体读取中断");
        }
        Thread w = waiter;
        if (w != null) {
            LockSupport.unpark(w);
        }
    }

    /**
     * 是否已结束（生产者投递完或失败）。
     *
     * @return true 表示不会再有新数据
     */
    public boolean isFinished() {
        return finished || failure != null;
    }

    /**
     * 队列里还有多少段未消费（用于 handler 返回后的排空判定）。
     *
     * @return 段数
     */
    public int pendingSegments() {
        synchronized (queue) {
            return queue.size();
        }
    }

    /**
     * 队列是否还有空位（背压判定：无空位时生产方不应再取字节）。
     *
     * @return true 表示可继续投递
     */
    public boolean hasRoom() {
        if (isFinished()) {
            return false;
        }
        synchronized (queue) {
            return queue.size() < capacity;
        }
    }

    /**
     * 创建一个一次性输入流（仅允许调用一次）。
     *
     * @return 请求体流
     */
    public InputStream newStream() {
        return new BodyStream();
    }

    /**
     * 消费端：阻塞式读取，由 worker 线程（虚拟线程）使用。
     */
    private final class BodyStream extends InputStream {
        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            while (true) {
                byte[] segment;
                synchronized (queue) {
                    segment = queue.peekFirst();
                    if (segment == null && isFinished()) {
                        IOException cause = failure;
                        if (cause != null) {
                            throw cause;
                        }
                        return -1;
                    }
                }
                if (segment == null) {
                    waiter = Thread.currentThread();
                    LockSupport.park(this);
                    waiter = null;
                    continue;
                }
                // 一段可能大于目标长度：按需切分，剩余部分留在队首
                int n = Math.min(len, segment.length);
                System.arraycopy(segment, 0, b, off, n);
                boolean freed;
                synchronized (queue) {
                    if (n == segment.length) {
                        queue.pollFirst();
                    } else {
                        byte[] rest = new byte[segment.length - n];
                        System.arraycopy(segment, n, rest, 0, rest.length);
                        queue.pollFirst();
                        queue.addFirst(rest);
                    }
                    freed = queue.size() < capacity;
                }
                if (freed) {
                    Runnable cb = onSpaceAvailable;
                    if (cb != null) {
                        cb.run();
                    }
                }
                return n;
            }
        }

        @Override
        public void close() {
            closed.set(true);
            // 唤醒可能阻塞在 park 上的同线程情形（防御）
            Thread w = waiter;
            if (w != null) {
                LockSupport.unpark(w);
            }
        }
    }

    /**
     * 本通道是否被消费方关闭过。
     *
     * @return true 表示已关闭
     */
    public boolean isClosed() {
        return closed.get();
    }
}
