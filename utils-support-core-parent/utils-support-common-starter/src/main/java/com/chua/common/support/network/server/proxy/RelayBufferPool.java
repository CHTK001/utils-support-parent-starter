package com.chua.common.support.network.server.proxy;

import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AIO 中转用的直接缓冲池（AioTcpProxyServer / AioHttpProxyServer 共用）。
 *
 * <p>{@code AsynchronousSocketChannel} 的读写只能落在直接缓冲上，而直接内存不受 GC
 * 及时回收：按连接分配时缓冲总量随并发连接数线性增长（一万连接约 640 MB），足以把
 * 整个 AIO 打成 {@code OutOfDirectMemoryError}。池化后总量恒定在
 * {@code max × bufferSize}。</p>
 *
 * <p>归还方必须保证缓冲已无在途读写回调（见 {@code AioTcpProxyServer.PipeReader} 的
 * {@code inflight} 计数）：提前归还会让两条连接共用同一块内存而互相污染。</p>
 *
 * <p>池内块数用原子计数维护——{@link ConcurrentLinkedQueue#size()} 是 O(n) 遍历，
 * 在每次连接结束都调用的热路径上不可用。</p>
 *
 * @author CH
 */
final class RelayBufferPool {

    /**
     * 空闲缓冲
     */
    private final ConcurrentLinkedQueue<ByteBuffer> pool = new ConcurrentLinkedQueue<>();
    /**
     * 池内块数（与 {@link #pool} 同步增减）
     */
    private final AtomicInteger pooled = new AtomicInteger();
    /**
     * 单块缓冲大小
     */
    private final int bufferSize;
    /**
     * 池内块数上限（超出后丢弃，交 GC 释放原生内存）
     */
    private final int max;

    /**
     * 创建缓冲池。
     *
     * @param bufferSize 单块缓冲字节数（必须大于 0）
     * @param max        池内块数上限
     */
    RelayBufferPool(int bufferSize, int max) {
        if (bufferSize <= 0) {
            throw new IllegalArgumentException("bufferSize 必须大于 0");
        }
        this.bufferSize = bufferSize;
        this.max = Math.max(1, max);
    }

    /**
     * 取一块已清空的缓冲（池空则新分配）。
     *
     * @return 直接缓冲
     */
    ByteBuffer acquire() {
        ByteBuffer buf = pool.poll();
        if (buf != null) {
            pooled.decrementAndGet();
            return buf.clear();
        }
        return ByteBuffer.allocateDirect(bufferSize);
    }

    /**
     * 归还缓冲（容量不符或池满则丢弃）。
     *
     * @param buf 待归还缓冲，可为 null
     */
    void release(ByteBuffer buf) {
        if (buf == null || buf.capacity() != bufferSize) {
            return;
        }
        if (pooled.incrementAndGet() <= max) {
            pool.offer(buf.clear());
        } else {
            pooled.decrementAndGet();
        }
    }

    /**
     * 丢弃全部空闲缓冲（服务停止时调用，让原生内存可被回收）。
     */
    void clear() {
        pool.clear();
        pooled.set(0);
    }
}
