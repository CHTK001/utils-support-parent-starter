package com.chua.common.support.network.server.proxy;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.aio.AioTcpServer;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 基于 AIO(Proactor/IOCP) 的 TCP 代理:接入连接与后端连接均为
 * AsynchronousSocketChannel,双端各一条虚拟线程做阻塞 Future 泵。
 *
 * <p>目标地址解析顺序:构造器/Setter 注入的固定目标 →
 * {@code ServerSetting.getHost()/getPort()}(作为后端地址语义)。</p>
 * @author CH
 * @since 2026/08/24
 */
@Slf4j
@Spi({"aio-tcp-proxy"})
public class AioTcpProxyServer extends AbstractServer {

    /**
     * 握手队列最小长度（等价于「用平台允许的最大队列」，内核按 somaxconn 截断）。
     */
    private static final int MIN_BACKLOG = 65536;

    /**
     * 中转缓冲池上限（块）。
     *
     * <p>AIO 读必须落在直接缓冲上，而直接缓冲不受 GC 及时回收：不池化时每连接
     * 2 × 32 KB，一万连接就是 ~640 MB 原生内存，足以把整个 JVM 打到
     * {@code OutOfDirectMemoryError}（AIO 任务集体失败）。池化后总量恒定为
     * 上限 × 32 KB ≈ 8 MB。</p>
     */
    private static final int RELAY_BUF_POOL_MAX = 256;

    /**
     * 单块中转缓冲大小（不小于默认值，避免比旧实现更小）。
     */
    private static final int RELAY_BUF_MIN = 32768;

    /**
     * 监听通道
     */
    private AsynchronousServerSocketChannel serverChannel;
    /**
     * IOCP 线程组
     */
    private AsynchronousChannelGroup group;
    /**
     * 虚拟线程池
     */
    private ExecutorService executor;
    /**
     * 后端连接超时定时器（connect 没有超时重载，靠自己定时关闭）。
     */
    private java.util.concurrent.ScheduledExecutorService connectTimer;
    /**
     * 固定后端目标(null 则回退 setting host/port)
     */
    private volatile InetSocketAddress target;

    /**
     * 中转缓冲池（实例级：同一服务内缓冲大小一致，跨实例不混用）。
     */
    private final java.util.concurrent.ConcurrentLinkedQueue<ByteBuffer> relayBufPool =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    /**
     * 池内块数（{@code ConcurrentLinkedQueue#size()} 是 O(n)，不能用它判上限）。
     */
    private final java.util.concurrent.atomic.AtomicInteger relayBufPooled =
            new java.util.concurrent.atomic.AtomicInteger();
    /**
     * 单块中转缓冲大小。
     */
    private final int relayBufSize;

    /**
     * 创建 AIO TCP 代理(SPI 入口,目标取 setting host/port)。
     *
     * @param setting 配置
     */
    public AioTcpProxyServer(ServerSetting setting) {
        super(setting);
        this.relayBufSize = Math.max(setting.getBufferSize(), RELAY_BUF_MIN);
    }

    /**
     * 从池中取一块中转缓冲（池空则新分配）。
     *
     * @return 已清空的直接缓冲
     */
    private ByteBuffer acquireRelayBuf() {
        ByteBuffer buf = relayBufPool.poll();
        if (buf != null) {
            relayBufPooled.decrementAndGet();
            return buf.clear();
        }
        return ByteBuffer.allocateDirect(relayBufSize);
    }

    /**
     * 归还中转缓冲（池满则丢弃，交 GC 释放原生内存）。
     *
     * @param buf 待归还缓冲
     */
    private void releaseRelayBuf(ByteBuffer buf) {
        if (buf == null || buf.capacity() != relayBufSize) {
            return;
        }
        if (relayBufPooled.incrementAndGet() <= RELAY_BUF_POOL_MAX) {
            relayBufPool.offer(buf.clear());
        } else {
            relayBufPooled.decrementAndGet();
        }
    }

    /**
     * 设置固定后端目标。
     *
     * @param host 后端主机
     * @param port 后端端口
     * @return 当前实例
     */
    public AioTcpProxyServer setTarget(String host, int port) {
        this.target = new InetSocketAddress(host, port);
        return this;
    }

    /**
     * 解析后端地址。
     *
     * @return 后端地址
     */
    private InetSocketAddress resolveTarget() {
        if (target != null) {
            return target;
        }
        return new InetSocketAddress(setting.getHost(), setting.getPort());
    }

    /**
     * Do开始
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("字节透传代理，加解密必须由端点完成");
        try {
            int threads = setting.getEventLoops() > 0
                    ? setting.getEventLoops() : Runtime.getRuntime().availableProcessors();
            group = AsynchronousChannelGroup.withFixedThreadPool(threads, r -> {
// 守护/后台线程：有独立生命周期，不适合交给通用执行器
                Thread t = new Thread(r, "aio-tcpproxy-iocp");
                t.setDaemon(true);
                return t;
            });
            serverChannel = AsynchronousServerSocketChannel.open(group);
            serverChannel.setOption(StandardSocketOptions.SO_REUSEADDR, setting.isSoReuseAddr());
            serverChannel.bind(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(MIN_BACKLOG));
            setting.setPort(((InetSocketAddress) serverChannel.getLocalAddress()).getPort());
            executor = Executors.newVirtualThreadPerTaskExecutor();
            connectTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "aio-tcpproxy-connect-timeout");
                t.setDaemon(true);
                return t;
            });
            acceptLoop();
            log.info("AIO TcpProxy started on {}:{} -> {} (iocpThreads={})",
                    setting.getHost(), setting.getPort(), resolveTarget(), threads);
        } catch (Exception e) {
            throw new RuntimeException("AIO TcpProxy 启动失败", e);
        }
    }

    /**
     * 接纳循环(纯回调):完成后补位续挂。
     */
    private void acceptLoop() {
        issueAccept();
    }

    /**
     * 挂起一次重叠 accept。
     */
    private void issueAccept() {
        // 不检查 running:start() 模板在 doStart 返回后才置位,首挂 accept 会因此永不发生
        if (serverChannel == null || !serverChannel.isOpen()) {
            return;
        }
        serverChannel.accept(null, new java.nio.channels.CompletionHandler<AsynchronousSocketChannel, Void>() {
            @Override
            public void completed(AsynchronousSocketChannel channel, Void attachment) {
                issueAccept();
                if (!accepting) {
                    // 优雅关闭中：不再接纳新连接
                    closeQuietly(channel);
                    return;
                }
                if (!tryAcquireConnection()) {
                    // 超限：直接关闭（TCP 代理无法回 503），拒绝数计入 metrics
                    closeQuietly(channel);
                    return;
                }
                handleClient(channel);
            }

            @Override
            public void failed(Throwable exc, Void attachment) {
                if (running && serverChannel != null && serverChannel.isOpen()) {
                    issueAccept();
                }
            }
        });
    }

    /**
     * 单连接处理:连后端 → 双向泵。
     *
     * @param client 接入通道
     */
    private void handleClient(AsynchronousSocketChannel client) {
        ProxySession session = new ProxySession(client);
        try {
            client.setOption(StandardSocketOptions.TCP_NODELAY, true);
        } catch (Exception e) {
            log.debug("[proxy] 操作失败，已忽略: {}", e.getMessage());
        }
        // 缓冲区按配置应用（默认不配置时无系统调用）
        applyChannelSocketOptions(client);
        InetSocketAddress addr = resolveTarget();
        AsynchronousSocketChannel backend;
        try {
            backend = AsynchronousSocketChannel.open(group);
            backend.setOption(StandardSocketOptions.TCP_NODELAY, true);
        } catch (java.io.IOException e) {
            log.debug("AIO TcpProxy 打开后端通道失败: {}", e.getMessage());
            session.close();
            return;
        }
        session.backend = backend;
        // 异步连接后端,完成后启动纯回调双向泵。
        // AsynchronousSocketChannel.connect 没有超时重载：自己定时关闭，否则黑洞后端上
        // 连接会一直挂起，白占连接配额与客户端通道。
        int connectTimeoutMs = setting.getReadTimeout() > 0 ? setting.getReadTimeout() : 10000;
        java.util.concurrent.ScheduledFuture<?> timeoutTask = connectTimer.schedule(() -> {
            if (!session.beginRelay()) {
                log.debug("AIO TcpProxy 连接后端超时: {}", addr);
                session.close();
            }
        }, connectTimeoutMs, TimeUnit.MILLISECONDS);
        backend.connect(addr, null, new java.nio.channels.CompletionHandler<Void, Void>() {
            @Override
            public void completed(Void result, Void attachment) {
                timeoutTask.cancel(false);
                // 与超时竞争：输掉的一方不得再启泵
                if (!session.beginRelay()) {
                    session.close();
                    return;
                }
                // 超时/关闭可能已经把两端关掉，此时不能再启泵
                if (!accepting || !client.isOpen() || !backend.isOpen()) {
                    session.close();
                    return;
                }
                new PipeReader(client, backend, session).start();
                new PipeReader(backend, client, session).start();
            }

            @Override
            public void failed(Throwable exc, Void attachment) {
                timeoutTask.cancel(false);
                log.debug("AIO TcpProxy 连接后端失败: {}", exc.getMessage());
                session.close();
            }
        });
    }

    /**
     * 一条代理连接的收尾句柄：两端通道 + 幂等释放。
     *
     * <p>双向泵各有一份关闭路径，任一方向 EOF/失败都会关闭两端，另一方向的回调随后
     * 也会走到关闭分支。若每处都直接 {@code decrementAndGet()}，一条连接会被减两次，
     * 活跃数迟早变成负数，{@link #tryAcquireConnection()} 的配额随之失真
     * （表现为「明明没那么多连接却一直被拒绝」）。因此一条连接只允许释放一次。</p>
     */
    private final class ProxySession {

        /**
         * 接入通道
         */
        private final AsynchronousSocketChannel client;
        /**
         * 后端通道（连接成功后才有）
         */
        private volatile AsynchronousSocketChannel backend;
        /**
         * 已释放标志
         */
        private final AtomicBoolean released = new AtomicBoolean(false);
        /**
         * 握手（连后端）胜负标志：与连接超时定时器竞争，只有一方能进入转发
         */
        private final AtomicBoolean relayStarted = new AtomicBoolean(false);

        /**
         * Proxy Session
         * @param client 参数
         */
        ProxySession(AsynchronousSocketChannel client) {
            this.client = client;
        }

        /**
         * 宣告进入转发阶段（连接超时/关闭之后再调用返回 false）。
         *
         * @return true 表示可以启动双向泵
         */
        boolean beginRelay() {
            return relayStarted.compareAndSet(false, true) && !released.get();
        }

        /**
         * 关闭两端并归还连接预算（幂等）。
         */
        void close() {
            relayStarted.set(true);
            if (!released.compareAndSet(false, true)) {
                return;
            }
            closeQuietly(client);
            closeQuietly(backend);
            releaseConnection();
        }
    }

    /**
     * 单向异步泵:src 读完成 → dst 写完成 → 续读,全程无阻塞。
     * 任一方向 EOF/失败即关闭两端,另一方向回调随之自然终止。
     */
    private final class PipeReader
            implements java.nio.channels.CompletionHandler<Integer, Void> {

        /**
         * 源通道
         */
        private final AsynchronousSocketChannel src;
        /**
         * 目标通道
         */
        private final AsynchronousSocketChannel dst;
        /**
         * 所属连接
         */
        private final ProxySession session;
        /**
         * 中转缓冲（池化，连接结束后归还）
         */
        private final ByteBuffer buf = acquireRelayBuf();
        /**
         * 本方向已结束
         */
        private final AtomicBoolean done = new AtomicBoolean(false);
        /**
         * 缓冲已归还（只归还一次）
         */
        private final AtomicBoolean bufReleased = new AtomicBoolean(false);
        /**
         * 在途读/写回调数：大于 0 时绝不能归还缓冲，否则会被下一条连接覆盖
         */
        private final AtomicInteger inflight = new AtomicInteger();

        /**
         * 创建单向泵。
         * @param dst 目标通道
         * @param src 源通道
         * @param session 所属连接
         * @return 返回值
        */
        PipeReader(AsynchronousSocketChannel src, AsynchronousSocketChannel dst, ProxySession session) {
            this.src = src;
            this.dst = dst;
            this.session = session;
        }

        /**
         * 启动(首次)读。
         */
        void start() {
            if (done.get()) {
                return;
            }
            // 用 accepting 而不是 running：AbstractServer 先置 accepting 再 bind/accept，
            // running 要等 doStart 返回才置位；用 running 会把抢在该窗口内完成的连接误关。
            if (!accepting || !src.isOpen()) {
                finish();
                return;
            }
            buf.clear();
            inflight.incrementAndGet();
            src.read(buf, null, this);
        }

        /**
         * 结束本方向：关闭两端，并在无在途操作时归还缓冲。
         */
        private void finish() {
            done.set(true);
            session.close();
            releaseIfIdle();
        }

        /**
         * 一个在途操作结束。
         */
        private void opEnd() {
            inflight.decrementAndGet();
            releaseIfIdle();
        }

        /**
         * 「已结束 + 无在途操作」才归还缓冲（归还后缓冲可能立刻被别的连接占用）。
         */
        private void releaseIfIdle() {
            if (done.get() && inflight.get() == 0 && bufReleased.compareAndSet(false, true)) {
                releaseRelayBuf(buf);
            }
        }

        /**
         * 写完成回调(提为字段复用,避免每次读完成都新建回调对象)。
         */
        private final java.nio.channels.CompletionHandler<Integer, Void> writeHandler =
                new java.nio.channels.CompletionHandler<Integer, Void>() {
                    @Override
                    public void completed(Integer w, Void attachment) {
                        if (done.get()) {
                            // 另一方向已经结束：不再续写，只把本方向的写操作收尾
                            opEnd();
                            return;
                        }
                        if (buf.hasRemaining()) {
                            dst.write(buf, null, this);
                            return;
                        }
                        opEnd();
                        start();
                    }

                    @Override
                    public void failed(Throwable exc, Void attachment) {
                        opEnd();
                        finish();
                    }
                };

        @Override
        public void completed(Integer n, Void attachment) {
            opEnd();
            if (done.get()) {
                return;
            }
            if (n == null || n < 0) {
                finish();
                return;
            }
            if (buf.position() == 0) {
                // 0 字节读（少见）：直接续读，避免空写
                start();
                return;
            }
            buf.flip();
            inflight.incrementAndGet();
            dst.write(buf, null, writeHandler);
        }

        @Override
        public void failed(Throwable exc, Void attachment) {
            opEnd();
            finish();
        }
    }

    /**
     * 静默关闭通道。
     *
     * @param ch 通道
     */
    private static void closeQuietly(AsynchronousSocketChannel ch) {
        if (ch != null) {
            try {
                ch.close();
            } catch (Exception e) {
                log.debug("[proxy] 关闭连接失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * Do停止Accepting
     */
    @Override
    protected void doStopAccepting() {
        if (serverChannel != null) {
            try {
                serverChannel.close();
            } catch (Exception e) {
                log.debug("[proxy] 关闭连接失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        if (executor != null) {
            executor.shutdownNow();
        }
        if (connectTimer != null) {
            connectTimer.shutdownNow();
        }
        if (group != null) {
            try {
                group.shutdownNow();
            } catch (Exception e) {
                log.debug("[proxy] 关闭连接失败，已忽略: {}", e.getMessage());
            }
        }
        // 归还池中直接缓冲的引用，让原生内存可被 GC 回收
        relayBufPool.clear();
        relayBufPooled.set(0);
        log.info("AIO TcpProxy stopped");
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.TCP;
    }

    /**
     * 获取活跃连接数。
     *
     * @return 活跃连接数
     */
    @Override
    public int getActiveConnections() {
        return metrics.getActiveConnections();
    }}