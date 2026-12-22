package com.chua.common.support.network.server.nio;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.cmd.OsFamily;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.ClassUtils;
import com.chua.common.support.utils.ThreadUtils;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.network.server.websocket.WebSocketProtocol;
import com.chua.common.support.network.server.websocket.WebSocketSession;
import com.chua.common.support.network.server.websocket.WebSocketUpgradeHandler;
import com.chua.common.support.network.ssl.SslUtils;
import com.chua.common.support.objects.annotation.OnMessage;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.chua.common.support.utils.StringUtils;

/**
 * 基于 NIO {@link ServerSocketChannel} 的 HTTP/1.1 服务器实现。
 *
 * <p>替代 {@code com.sun.net.httpserver.HttpServer}，从根本上解决单 acceptor + 无法调优的限制。
 * 使用 ServerSocketChannel（阻塞模式）accept 连接，每个连接分配一个虚拟线程处理请求，
 * 支持 HTTP/1.1 Keep-Alive 连接复用。</p>
 *
 * <p>特性：
 * <ul>
 *   <li>Selector 无关 — 阻塞 accept + 虚拟线程阻塞 I/O，简洁高效</li>
 *   <li>完全可控的 backlog / SO_REUSEADDR / TCP_NODELAY / bufferSize</li>
 *   <li>HTTP/1.1 Keep-Alive 连接复用</li>
 *   <li>SSE (Server-Sent Events) chunked transfer 流式推送</li>
 *   <li>WebSocket 升级 — 请求头携带 {@code Upgrade: websocket} 时自动切换为帧协议，
 *       支持 {@code @OnMessage} 注解方法与 {@link #onSubscribe(String, ServerHandler)} 订阅</li>
 *   <li>SSL/TLS — 自签名证书一键生成（{@code selfSignedAuto}）或 KeyStore/PEM 加载</li>
 * </ul>
 *
 * @author CH
 * @since 2026/08/12
 */
@Slf4j
@Spi({"nio", "nio-http"})
public class NioHttpServer extends AbstractServer {

    /**
     * 服务器通道
     */
    private ServerSocketChannel serverChannel;
    /**
     * 多 Selector 分片:每分片一个事件循环线程,解决单事件循环在高并发下的瓶颈
     */
    private Selector[] selectors;
    /**
     * 每分片对应的待写 key 队列(worker 只入队,由对应分片事件循环统一注册 OP_WRITE)
     */
    private java.util.Queue<SelectionKey>[] pendingWriteQueues;
    /**
     * 每分片对应的"写完成待恢复 OP_READ"队列:worker 直写排空后入队,事件循环统一恢复 OP_READ
     */
    private java.util.Queue<SelectionKey>[] rearmReadQueues;
    /**
     * Pendingacceptqueues
     */
    private java.util.Queue<SocketChannel>[] pendingAcceptQueues;

    /**
     * 待注册的监听通道（摘流后恢复接纳时使用）。
     *
     * <p>恢复接纳需要重新 bind 一个 {@link ServerSocketChannel}。跨线程 {@code register}
     * 与事件循环里的 {@code select()} 是竞态：{@code wakeup()} 只能把线程从 select 唤醒，
     * 不能保证 register 与 select 的先后（连续启停时 OP_ACCEPT 可能完全不触发）。
     * 这里与普通连接的注册采用同一套办法——调用线程只发布通道，由分片 0 的事件循环
     * 线程自己完成 register。</p>
     */
    private volatile ServerSocketChannel pendingAcceptChannel;

    /**
     * 握手队列最小长度（等价于「用平台允许的最大队列」，内核按 somaxconn 截断）。
     */
    private static final int HANDSHAKE_BACKLOG = 65536;

    /**
     * 执行器
     */
    /** 流式诊断开关（`-Dstream.debug=true`，仅排查用，默认零开销） */
    private static final boolean DEBUG_STREAM = Boolean.getBoolean("stream.debug");

    private ExecutorService executor;    /**
     * Acceptor池
     */
    private ExecutorService acceptorPool;
    /**
     * SSL上下文
     */
    private SSLContext sslContext;

    /**
     * WebSocket 主题处理器映射（topic -> handlers）。
     */
    private final Map<String, List<ServerHandler>> wsTopicHandlers = new ConcurrentHashMap<>();

    /**
     * 当前活跃的 WebSocket 连接。
     */
    private final List<WsConnection> wsConnections = new CopyOnWriteArrayList<>();

    /**
     * 头体合并写阈值：响应头+体不超过该字节数时合并成单个 ByteBuffer 一次写出。
     * <p>非合并时每次响应要两次 {@code SocketChannel.write}(header/body 各一次),
     * Windows 上每次内核态往返成本明显,合并后每请求只写一次。</p>
     * <p>可通过 {@code -Dnio.combine=<字节数>} 覆盖,设为 {@code 0} 即彻底关闭合并;
     * 该属性在类初始化时读取一次,运行时无额外开销。</p>
     */
    private static final int COMBINE_THRESHOLD = Integer.getInteger("nio.combine", 65536);

    /**
     * 事件循环 select() 超时(毫秒): 可通过 -Dbench.nio.select.timeout 覆盖, 默认 50ms.
     * <p>基准测试中实测事件循环通常几微秒内就有就绪事件, 超时仅用于兜底; 该属性在类
     * 初始化时读取一次, 运行时无额外开销.</p>
     */
    private static final long SELECT_TIMEOUT_MS = Long.parseLong(System.getProperty("bench.nio.select.timeout", "50"));

    /**
     * 单条连接一次 pipeline 最多连续处理的请求数。
     *
     * <p>HTTP/1.1 允许客户端在一条 keep-alive 连接上连续发多条请求，服务端必须按序回应。
     * 但内联路径跑在事件循环线程上，一条连接上无限重放会独占整个分片；到上限就停止重放、
     * 恢复 OP_READ 让出线程，剩余字节仍留在解析缓冲中，下次读事件继续。</p>
     */
    private static final int MAX_PIPELINE_DEPTH = Integer.getInteger("nio.pipeline.max", 4096);

    /**
     * 读缓冲下限（字节）：低于此值会让大请求头/请求体被拆成过多系统调用。
     */
    private static final int MIN_READ_BUFFER_SIZE = 4096;

    /**
     * 将响应头与体追加到连接的写队列,小响应合并成单个缓冲以减少 socket 写次数。
     * <p>调用方需持有 {@code st.writeQueue} 的锁。</p>
     * @param st 连接状态
     * @param header 已编码的响应头缓冲
     * @param body 响应体缓冲,可为 null 或已写尽
     */
    private static void appendResponseBuffers(ConnectionState st, ByteBuffer header, ByteBuffer body) {
        if (body != null && body.hasRemaining()
                && header.remaining() + body.remaining() <= COMBINE_THRESHOLD) {
            // 小响应:头体合并为单缓冲,一次 write 完成(对齐 AioHttpServer 的极限优化)
            int total = header.remaining() + body.remaining();
            ByteBuffer combined = st.takeCombineBuffer(total);
            combined.put(header).put(body);
            combined.flip();
            st.writeQueue.add(combined);
            st.pendingWriteBytes += total;
            // 探针: 记录每笔响应的入队(这样 [E] 与第一个 [W] 的差值 = 排队等待 OP_WRITE 的时间)
            WriteProbe.enqueued(total);
            return;
        }
        st.writeQueue.add(header);
        st.pendingWriteBytes += header.remaining();
        WriteProbe.enqueued(header.remaining());
        if (body != null && body.hasRemaining()) {
            st.writeQueue.add(body);
            st.pendingWriteBytes += body.remaining();
        }
    }

    /**
     * 字节数组版本的入队：与 {@link #appendResponseBuffers} 语义一致，但省掉两个
     * {@code ByteBuffer.wrap} 包装对象。
     *
     * <p>{@code NioServerResponse#complete()} 手里本来就是 {@code byte[]}，原先必须
     * 先包成两个 ByteBuffer 才能交给写出方（JFR：包装对象占全部申请的 15%）。</p>
     *
     * <p>调用方需持有 {@code st.writeQueue} 的锁。</p>
     *
     * @param st 连接状态
     * @param header 已编码的响应头
     * @param body 响应体，可为 null
     */
    private static void appendResponseBuffers(ConnectionState st, byte[] header, byte[] body) {
        int bodyLength = body == null ? 0 : body.length;
        int total = header.length + bodyLength;
        if (total <= COMBINE_THRESHOLD) {
            ByteBuffer combined = st.takeCombineBuffer(total);
            combined.put(header);
            if (bodyLength > 0) {
                combined.put(body);
            }
            combined.flip();
            st.writeQueue.add(combined);
            st.pendingWriteBytes += total;
            WriteProbe.enqueued(total);
            return;
        }
        // 超大响应不做合并：直接包装数组（此处每条响应才两个包装对象，且是低频路径）
        st.writeQueue.add(ByteBuffer.wrap(header));
        st.pendingWriteBytes += header.length;
        WriteProbe.enqueued(header.length);
        if (bodyLength > 0) {
            st.writeQueue.add(ByteBuffer.wrap(body));
            st.pendingWriteBytes += bodyLength;
        }
    }

    /**
     * 内联路径（事件循环线程同步写）的写出回调，按连接复用一个实例。
     *
     * <p>同时实现三个接口：{@code BiConsumer<ByteBuffer,ByteBuffer>} 是
     * {@code NioServerResponse#setAsyncWriter} 的通用契约，
     * {@code Consumer<byte[]>} 是流式直写契约，
     * {@link NioServerResponse.ByteArrayAsyncWriter} 让 {@code complete()} 能把
     * {@code byte[]} 直接交过来，不必先包成 ByteBuffer。</p>
     */
    private final class InlineWriter implements java.util.function.BiConsumer<ByteBuffer, ByteBuffer>,
            java.util.function.Consumer<byte[]>, NioServerResponse.ByteArrayAsyncWriter {

        private final ConnectionState st;
        private final SelectionKey key;

        InlineWriter(ConnectionState st, SelectionKey key) {
            this.st = st;
            this.key = key;
        }

        @Override
        public void accept(ByteBuffer header, ByteBuffer body) {
            synchronized (st.writeQueue) {
                appendResponseBuffers(st, header, body);
            }
            flushInlineWrite(st, key);
        }

        @Override
        public void write(byte[] header, byte[] body) {
            synchronized (st.writeQueue) {
                appendResponseBuffers(st, header, body);
            }
            flushInlineWrite(st, key);
        }

        @Override
        public void accept(byte[] bytes) {
            enqueueStream(st, key, bytes);
            flushInlineWrite(st, key);
            finishSseIfClosed(st, key, st.writeQueue.isEmpty());
        }
    }

    /**
     * worker（虚拟线程直写）路径的写出回调，同样按连接复用一个实例。
     *
     * <p>与 {@link InlineWriter} 的区别：响应字节只入队，由
     * {@link #processRequestDirectWrite} 统一排空；流式分片则在本回调里立即排空，
     * 保持原有 SSE 背压语义。</p>
     */
    private final class DirectWriter implements java.util.function.BiConsumer<ByteBuffer, ByteBuffer>,
            java.util.function.Consumer<byte[]>, NioServerResponse.ByteArrayAsyncWriter {

        private final ConnectionState st;
        private final SelectionKey key;

        DirectWriter(ConnectionState st, SelectionKey key) {
            this.st = st;
            this.key = key;
        }

        @Override
        public void accept(ByteBuffer header, ByteBuffer body) {
            synchronized (st.writeQueue) {
                appendResponseBuffers(st, header, body);
            }
        }

        @Override
        public void write(byte[] header, byte[] body) {
            synchronized (st.writeQueue) {
                appendResponseBuffers(st, header, body);
            }
        }

        @Override
        public void accept(byte[] bytes) {
            enqueueStream(st, key, bytes);
            boolean drained;
            synchronized (st.writeQueue) {
                drained = drainWriteQueue(st, key);
            }
            finishSseIfClosed(st, key, drained);
        }
    }

    /**
     * SSE 收尾：{@code sseClose()} 之后（终止块已入队）释放连接。
     *
     * <p>流式响应没有 handler 收尾——{@code sseClose()} 只写入终止块并标记通道关闭，
     * 若不在这里释放，连接会一直挂在 selector 上（浏览器复用连接时尤为明显）。
     * 两条路径都交给事件循环线程执行 close，避免跨线程操作 interestOps：</p>
     * <ul>
     *   <li>队列已排空：投递 rearm 队列，事件循环按 {@code keepAlive=false} 关闭；</li>
     *   <li>仍有残留（对端背压）：投递 OP_WRITE 续写，写完后同样按 {@code keepAlive=false} 关闭。</li>
     * </ul>
     *
     * @param st       连接状态
     * @param key      选择键
     * @param drained  待写队列是否已排空
     */
    private void finishSseIfClosed(ConnectionState st, SelectionKey key, boolean drained) {
        NioServerResponse sse = st.sseResponse;
        if (sse == null || !sse.isChannelClosed()) {
            return;
        }
        st.keepAlive = false;
        st.sseResponse = null;
        if (drained) {
            rearmReadQueues[st.shard].add(key);
        } else {
            pendingWriteQueues[st.shard].add(key);
        }
        selectors[st.shard].wakeup();
    }

    /**
     * 流式分片入队(SSE/{@code writeRaw}):受单连接背压门限约束。
     *
     * <p>与 {@link #appendResponseBuffers} 的区别:这里是**生产端持续推送**的路径,
     * 慢客户端会让队列无界增长,所以必须在入队前检查
     * {@link ServerSetting#getMaxPendingWriteBytes()};超限视为慢消费者,
     * 关闭连接并丢弃该分片(整帧语义,不会写出半帧)。</p>
     *
     * @param st    连接状态
     * @param key   选择键
     * @param bytes 分片字节
     */
    private void enqueueStream(ConnectionState st, SelectionKey key, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        // 连接已关闭(客户端断开 / 首帧写失败):标记流式响应已收尾,让推流与保活线程
        // 看到 isChannelClosed() 后自行退出,否则帧会无止境地堆进无人排空的队列。
        if (st.closed.get()) {
            NioServerResponse sse = st.sseResponse;
            if (sse != null) {
                sse.markChannelClosed();
            }
            return;
        }
        long max = setting.getMaxPendingWriteBytes();
        synchronized (st.writeQueue) {
            if (max > 0 && st.pendingWriteBytes + bytes.length > max) {
                // 慢客户端:队列已到门限。这里不阻塞等待——SSE 生产者可能正是事件循环线程,
                // 阻塞它会连同该分片上的所有连接一起卡死。关闭连接是唯一安全的选择:
                // 响应体已无法在有限内存内完整送达。
                log.warn("NIO 待写队列超过背压门限 (pending={}, max={}, remote={}),关闭连接",
                        st.pendingWriteBytes, max, safeRemote(st.channel));
                st.keepAlive = false;
                st.inWorker = false;
                closeConn(key, st);
                return;
            }
            st.writeQueue.add(ByteBuffer.wrap(bytes));
            st.pendingWriteBytes += bytes.length;
        }
    }

    /**
     * 创建 NioHttpServer 实例
     * @param setting setting
     */
    public NioHttpServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * Do开始
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 实现请改用 ServerSetting#ssl（SslConfig.auto 或 keyStore/pem）启用 TLS");
        try {
            // 基准测试快速路径:bench.fast=true 时强制内联派发,echo 等微秒级 handler 跳过虚拟线程
            // 提交与 Selector 唤醒往返,在 event loop 线程直接解析+处理+写出,追求极限吞吐
            if ("true".equals(System.getProperty("bench.fast"))) {
                setting.setInlineDispatch(true);
            }
            ServerSetting.SslConfig ssl = setting.getSsl();
            sslContext = SslUtils.autoSsl(ssl);
            if (sslContext != null) {
                log.info("NIO HttpServer SSL enabled (selfSigned={})", ssl.isSelfSigned());
            }

            serverChannel = ServerSocketChannel.open();
            // 非阻塞 accept:Selector 事件循环驱动,真正的 NIO 响应式接入,
            // 避免阻塞 accept 单点瓶颈,提升高并发连接接纳吞吐
            serverChannel.configureBlocking(false);
            serverChannel.setOption(StandardSocketOptions.SO_REUSEADDR, setting.isSoReuseAddr());
            // 内核接收窗口跟随 maxReadBufferSize（默认 256KB）：必须在 bind 前设到监听通道，
            // accepted 连接才会继承生效；accept 后逐连接补设实测只收回约一半收益
            // （256KB 请求读次数 15.8→3.5 次/请求，QPS +20~30%）。显式设窗口会关闭内核接收自调优。
            serverChannel.setOption(StandardSocketOptions.SO_RCVBUF, Math.max(setting.getMaxReadBufferSize(), Math.max(setting.getBufferSize(), 16384)));
            // 高并发连接接纳：backlog 用平台允许的最大队列。内核会按 somaxconn 截断，
            // 配得大不会预分配内存，也不会因此拒绝「突发建连」——真正的硬上限在系统参数里
            int backlog = setting.resolveBacklog(HANDSHAKE_BACKLOG);
            serverChannel.bind(new InetSocketAddress(setting.getHost(), setting.getPort()), backlog);

            // 回填实际端口（port=0 时由系统分配）
            InetSocketAddress bound = (InetSocketAddress) serverChannel.getLocalAddress();
            setting.setPort(bound.getPort());

            executor = Executors.newVirtualThreadPerTaskExecutor();
            // 多 Selector 分片:每分片一个事件循环线程,连接按 hash 分散注册,
            // 解决单事件循环在高并发(2000+)下成为吞吐瓶颈的问题(类 Netty 主从模型)。
            // OP_ACCEPT 由事件循环线程 0 自行注册(eventLoop 内与 select 同线程,见下),
            // 新连接入队后由目标分片线程自行 register(与 select 同线程),消除跨线程注册竞态。
            // 分片数上限 2 为实测稳定值:Windows 下 Selector 数 >2 时(4/8 分片实测)
            // 出现请求超时/连接被拒(WindowsSelectorImpl 多 Selector 并发稳定性限制),
            // 与"百万级 RPS"目标冲突但无法在本平台规避,保持 2 分片确保零失败
            int eventLoops = setting.getEventLoops();
            boolean windows = OsFamily.current().isWindows();
            // 分片数统一由 ServerSetting#resolveEventLoops 决定：平台差异（Windows 上
            // WindowsSelectorImpl 多 Selector 并发 select 会丢读事件，故 4 为硬上限）
            // 只在一处收敛，避免各实现各写一套 clamp、结论互相矛盾。
            eventLoops = setting.resolveEventLoops(Runtime.getRuntime().availableProcessors(), windows);
            if ("true".equals(System.getProperty("bench.fast"))) {
                // 基准测试:bench.el 系统属性可强制 event loops 数量(绕过 Windows clamp),
                // 用于验证不同分片数下的吞吐拐点
                String el = System.getProperty("bench.el");
                if (el != null) {
                    try {
                        eventLoops = Math.max(1, Integer.parseInt(el));
                    } catch (NumberFormatException e) {
                        log.debug("[nio] 解析 bench.el 失败，沿用 {}: {}", eventLoops, e.getMessage());
                    }
                }
            }
            eventLoops = Math.max(1, eventLoops);
            selectors = new Selector[eventLoops];
            pendingWriteQueues = new java.util.Queue[eventLoops];
            @SuppressWarnings("unchecked")
            java.util.Queue<SelectionKey>[] queues = new java.util.concurrent.ConcurrentLinkedQueue[eventLoops];
            @SuppressWarnings("unchecked")
            java.util.Queue<SelectionKey>[] rearmQueues = new java.util.concurrent.ConcurrentLinkedQueue[eventLoops];
            @SuppressWarnings("unchecked")
            java.util.Queue<SocketChannel>[] acceptQueues = new java.util.concurrent.ConcurrentLinkedQueue[eventLoops];
            for (int i = 0; i < eventLoops; i++) {
                selectors[i] = Selector.open();
                queues[i] = new java.util.concurrent.ConcurrentLinkedQueue<>();
                rearmQueues[i] = new java.util.concurrent.ConcurrentLinkedQueue<>();
                acceptQueues[i] = new java.util.concurrent.ConcurrentLinkedQueue<>();
            }
            pendingWriteQueues = queues;
            rearmReadQueues = rearmQueues;
            pendingAcceptQueues = acceptQueues;
            // serverChannel 注册移到事件循环线程 0 内部(eventLoop(0) 启动后自行注册):
            // 主线程跨线程 register 到 selectors[0] 与事件循环 select() 存在竞态,
            // 连续启停/快速启停时 OP_ACCEPT 可能不被感知(单 Selector 实验 0 失败证实);
            // 由事件循环线程自己注册 + select 同线程执行,彻底消除竞态
            acceptorPool = ThreadUtils.newDaemonFixedThreadPool(eventLoops, "nio-event-loop");
            for (int i = 0; i < eventLoops; i++) {
                final int idx = i;
                // execute + 最外层兜底:任何异常(含被 FutureTask 吞掉的)都记录完整堆栈,
                // 避免事件循环线程静默死亡导致该分片全部连接超时(高并发下实测 QPS 从 5k+ 掉到 0)
                acceptorPool.execute(() -> {
                    try {
                        eventLoop(idx);
                    } catch (Throwable t) {
                        log.error("nio event-loop[{}] 终止,堆栈: {}", idx, t.getMessage(), t);
                    }
                });
            }

            log.info("NIO HttpServer started on {}:{} (backlog={}, eventLoops={}, reactive=true)",
                    setting.getHost(), setting.getPort(), backlog, eventLoops);
        } catch (Exception e) {
            throw new RuntimeException("NIO HttpServer 启动失败", e);
        }
    }

    /**
     * 事件循环(分片版):每分片一个 Selector + 线程,处理该分片连接的 OP_READ/OP_WRITE。
     * 分片 0 额外承载 OP_ACCEPT。连接不占线程;完整请求解析后提交虚拟线程 worker 池执行 handler 链。
     * @param idx 索引，不允许为 null
     */
    private void eventLoop(int idx) {
        Selector sel = selectors[idx];
        java.util.Queue<SelectionKey> writeQueue = pendingWriteQueues[idx];
        log.info("nio event-loop[{}] started, selector={}", idx, sel);
        // 分片 0 承载 OP_ACCEPT:由本事件循环线程自行注册 serverChannel(与 select 同线程),
        // 消除主线程跨线程 register 与 select 之间的竞态(连续启停时 OP_ACCEPT 感知不到)
        if (idx == 0) {
            registerAcceptChannel(sel);
        }
        // 关键竞态防护:doStart() 里 submit 本任务时 running 可能仍为 false(start() 在 doStart()
        // 返回后才置 true)。若事件循环线程抢跑先执行 while(running) 判断,将立即退出,
        // 导致该分片 accept/read/write 全部停摆(单连接随机 20% 失败、高并发必现)。
        // 等待 running 变 true 再进入主循环(限时兜底,避免 start() 失败时线程永久阻塞)。
        long spinDeadline = System.nanoTime() + 5_000_000_000L;
        while (!running) {
            if (System.nanoTime() > spinDeadline) {
                break;
            }
            Thread.onSpinWait();
        }
        while (running) {
            try {
                // 探针: 事件循环进入 select 前
                WriteProbe.selEnter();
                sel.select(SELECT_TIMEOUT_MS);
                // 探针: 事件循环离开 select 返回
                WriteProbe.selExit();
                // worker 直写排空后:本分片事件循环统一恢复 OP_READ(与 select 同线程,无跨线程竞态)
                SelectionKey rk;
                while ((rk = rearmReadQueues[idx].poll()) != null) {
                    try {
                        if (rk.isValid()) {
                            ConnectionState rst = (ConnectionState) rk.attachment();
                            if (rst != null && rst.bodyPumpQueued) {
                                // 流式请求体：worker 消费出空位后，由事件循环补喂读缓冲残留
                                rst.bodyPumpQueued = false;
                                pumpBodyOnLoop(rk, rst);
                                continue;
                            }
                            if (rst != null && rst.keepAlive && running) {
                                rk.interestOps(SelectionKey.OP_READ);
                                rst.inWorker = false;
                            } else if (rst != null) {
                                closeConn(rk, rst);
                            }
                        }
                    } catch (Exception e) {
                        // 对已取消(客户端断开)的 key 操作会抛 CancelledKeyException,
                        // 绝不能让它逃出事件循环线程,否则该分片所有连接静默血崩(0 吞吐)
                        closeQuietly(rk.channel() instanceof SocketChannel sc ? sc : null);
                    }
                }
                // 统一在本分片事件循环线程注册 OP_WRITE(worker 只入队 + wakeup,避免跨线程 interestOps 竞态)
                SelectionKey wk;
                while ((wk = writeQueue.poll()) != null) {
                    try {
                        if (wk.isValid()) {
                            wk.interestOps(SelectionKey.OP_WRITE);
                        }
                    } catch (Exception e) {
                        closeQuietly(wk.channel() instanceof SocketChannel sc ? sc : null);
                    }
                }
                // 注册新连接:由本分片事件循环线程自行 register(与 select 同线程),
                // 彻底消除跨线程 register 与 select() 的竞态(高并发下可致请求超时)
                SocketChannel ac;
                while ((ac = pendingAcceptQueues[idx].poll()) != null) {
                    if (!ac.isOpen()) {
                        releaseConnection();
                        continue;
                    }
                    try {
                        ConnectionState st = new ConnectionState(ac, setting.getMaxRequestSize(), setting.getCharset());
                        st.shard = idx;
                        ac.register(sel, SelectionKey.OP_READ, st);
                    } catch (Exception e) {
                        closeQuietly(ac);
                        releaseConnection();
                    }
                }
                // 摘流后恢复接纳：新监听通道同样由本线程注册（见 pendingAcceptChannel 注释）
                if (idx == 0 && pendingAcceptChannel != null) {
                    registerAcceptChannel(sel);
                }
                // 探针: 每轮事件循环选中的 key 数量 (KS)
                WriteProbe.keysSelected(sel.selectedKeys().size());
                // 连接风暴优先：先排空 acceptable key，避免它排在大量 read key 之后，
                // 让内核 accept 队列在这几十毫秒里溢出（Windows 满队列直接回 RST）。
                // 只处理 OP_ACCEPT，其余 key 仍交给下方统一遍历；异常只记录，不杀事件循环。
                if (idx == 0) {
                    java.util.Iterator<SelectionKey> acceptIt = sel.selectedKeys().iterator();
                    while (acceptIt.hasNext()) {
                        SelectionKey ak = acceptIt.next();
                        if (!ak.isValid() || !ak.isAcceptable()) {
                            continue;
                        }
                        acceptIt.remove();
                        try {
                            handleAccept(ak);
                        } catch (Throwable t) {
                            log.warn("Event loop[{}] accept error: {} -> {}", idx,
                                    t.getClass().getSimpleName(), t.getMessage(), t);
                        }
                    }
                }
                java.util.Iterator<SelectionKey> it = sel.selectedKeys().iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();
                    try {
                        if (!key.isValid()) {
                            continue;
                        }
                        if (key.isAcceptable()) {
                            handleAccept(key);
                        } else if (key.isReadable()) {
                            handleRead(key);
                        } else if (key.isWritable()) {
                            handleWrite(key);
                        }
                    } catch (Throwable t) {
                        // 单个连接异常(如并发关闭导致的 CancelledKeyException/RuntimeException)
                        // 只清理该连接,不允许杀死整个事件循环线程
                        log.warn("Event loop[{}] key error: {} -> {}, closing conn", idx,
                                t.getClass().getSimpleName(), t.getMessage(), t);
                        // 必须走 closeConn：它负责取消 key、关通道、标记 SSE 收尾并归还
                        // 连接预算。异常路径若只 cancel+close，会漏还预算（连接上限逐步耗尽）
                        // 且让 SSE 保活线程永远看不到断链。
                        ConnectionState st = (ConnectionState) key.attachment();
                        if (st != null) {
                            closeConn(key, st);
                        }
                    }
                }
            } catch (Throwable t) {
                // 事件循环线程绝不能死:任何未预期异常(含 Runtime/Error)都只记录并继续,
                // 否则该分片连接的 accept/read/write 全部停摆(高并发压力下实测请求 100% 超时)
                if (running) {
                    log.warn("Event loop[{}] error: {} -> {}", idx, t.getClass().getSimpleName(), t.getMessage(), t);
                }
            }
        }
    }

    /**
     * 处理Accept。
     *
     * <p>一次就绪批量 drain（上限 {@link ServerSetting#getAcceptBatch()}）：突发建连时
     * accept 队列会瞬间积压几百上千个已完成握手的连接，一次只 accept 一个会让队尾排到客户端超时。
     * 批量必须有上限，否则单分片在 accept 上停留过久会拖慢已建立连接的读写。</p>
     *
     * <p>每个连接先过连接预算（{@link #tryAcquireConnection()}）：CAS 判上限 + 计数，
     * 超限直接回 503 并关闭，绝不把「已经超卖」的连接注册进 Selector —— 那才是百万连接
     * 场景下真正 OOM 的来源。</p>
     *
     * @param key 键，不允许为 null
     * @throws IOException 异常
     */
    private void handleAccept(SelectionKey key) throws IOException {
        // 连接风暴时一轮排空内核 accept 队列：Windows 把 backlog 静默截断到约 200，队列一满
        // 就回 RST（这些连接根本到不了 tryAcquireConnection）。固定只 accept batch 条就返回
        // 会让剩余连接在后续 select 周期里持续溢出，因此 drain 到 accept()==null 为止。
        // acceptBatch 退化为每轮安全阀，避免 SYN 洪泛独占事件循环分片。
        int budget = Math.max(setting.getAcceptBatch(), 1);
        long wakeMask = 0L;
        int drained = 0;
        while (drained < budget) {
            SocketChannel accepted = serverChannel.accept();
            if (accepted == null) {
                break;
            }
            drained++;
            if (!accepting) {
                // 优雅关闭中：不再接纳。回 503 + Connection: close（而非静默断连），
                // 让上游/负载均衡立刻把流量改投其它实例。
                writeDrainingAndClose(accepted);
                continue;
            }
            if (!tryAcquireConnection()) {
                // 超限：尽量回一个明确的 503 让上游摘流，然后关闭
                writeOverloadAndClose(accepted);
                continue;
            }
            // 缓冲区按配置应用（默认 0 = 不动内核默认值，无额外系统调用）
            applyChannelSocketOptions(accepted);
            // SSL 场景:回退虚拟线程阻塞路径(SSL 通道无法注册 Selector)
            if (sslContext != null) {
                accepted.configureBlocking(true);
                accepted.setOption(StandardSocketOptions.TCP_NODELAY, setting.isTcpNoDelay());
                // 握手与连接处理整体移入虚拟线程 worker:在事件循环线程内构造 SslSocketChannel
                // 会执行阻塞握手(readNet 等待 ClientHello),占住事件循环导致偶发/稳定握手失败
                // (Unrecognized SSL message),且阻塞其他连接的 accept/read 处理
                executor.submit(() -> {
                    try {
                        SocketChannel client = new SslSocketChannel(accepted, sslContext.createSSLEngine());
                        handleConnection(client);
                    } catch (IOException e) {
                        log.warn("TLS 握手失败，关闭连接: {}", e.getMessage(), e);
                        closeQuietly(accepted);
                        releaseConnection();
                    }
                });
                continue;
            }
            // 非阻塞注册:连接按 hash 分散到各分片,由目标分片事件循环线程自行 register
            accepted.configureBlocking(false);
            accepted.setOption(StandardSocketOptions.TCP_NODELAY, setting.isTcpNoDelay());
            int shard = (accepted.hashCode() & Integer.MAX_VALUE) % selectors.length;
            // 只入队:register 动作交由目标分片事件循环线程执行(与 select 同线程),
            // 避免跨线程 register 与 select() 的竞态导致 OP_READ 感知不到、请求超时
            pendingAcceptQueues[shard].add(accepted);
            wakeMask |= 1L << shard;
        }
        // 按分片聚合 wakeup：一轮上千次 wakeup 会让 selector 自旋空转
        for (int i = 0; i < selectors.length; i++) {
            if ((wakeMask & (1L << i)) != 0) {
                selectors[i].wakeup();
            }
        }
    }

    /**
     * 对超出连接上限的客户端回 503 后关闭。
     *
     * <p>只做一次尽力而为的短写：此时连请求都还没读，写失败也无所谓，关键是别让连接
     * 挂在那里等超时（那会白白占住一个 fd）。</p>
     *
     * @param channel 刚 accept 的连接
     */
    /**
     * 排空期拒绝新连接：回 503 + {@code Connection: close}，随后关闭。
     *
     * <p>与 {@link #writeOverloadAndClose(SocketChannel)} 分开：过载语义是「连接数超限」，
     * 排空语义是「实例正在下线」，上游据此决定是摘一台还是缩容——返回笼统的过载文案
     * 会让运维误判容量问题。</p>
     *
     * @param channel 刚 accept 的连接
     */
    private void writeDrainingAndClose(SocketChannel channel) {
        try {
            byte[] body = "Service Unavailable: server is shutting down".getBytes(StandardCharsets.UTF_8);
            ByteBuffer resp = ByteBuffer.wrap((
                    "HTTP/1.1 503 Service Unavailable\r\n"
                            + "Content-Type: text/plain; charset=utf-8\r\n"
                            + "Content-Length: " + body.length + "\r\n"
                            + "Retry-After: 1\r\n"
                            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            channel.configureBlocking(false);
            channel.write(new ByteBuffer[]{resp, ByteBuffer.wrap(body)});
        } catch (Exception e) {
            log.debug("[nio] 写 503 排空响应失败，直接关闭: {}", e.getMessage());
        } finally {
            closeQuietly(channel);
        }
    }

    private void writeOverloadAndClose(SocketChannel channel) {
        try {
            if (setting.isRejectWith503()) {
                int max = setting.getMaxConnections();
                byte[] body = ("Service Unavailable: connection limit reached (maxConnections="
                        + max + ")").getBytes(StandardCharsets.UTF_8);
                ByteBuffer resp = ByteBuffer.wrap((
                        "HTTP/1.1 503 Service Unavailable\r\n"
                                + "Content-Type: text/plain; charset=utf-8\r\n"
                                + "Content-Length: " + body.length + "\r\n"
                                + "Retry-After: 1\r\n"
                                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                channel.configureBlocking(false);
                channel.write(new ByteBuffer[]{resp, ByteBuffer.wrap(body)});
            }
        } catch (Exception e) {
            log.debug("[nio] 写 503 拒绝响应失败，直接关闭: {}", e.getMessage());
        } finally {
            closeQuietly(channel);
        }
    }

    /**
     * 处理读取
     * @param key 键，不允许为 null
     * @return 返回值
     * @throws IOException 异常
    */
    /**
     * 流式请求体：队列满时暂停读，等 worker 消费后再挂回。
     *
     * <p>摘挂必须与 {@code inWorker/readCleared} 使用同一把 {@code key} 监视器，否则会重演
     * 「读兴趣丢失 → 连接停摆」。</p>
     *
     * @param key 选择键
     * @param st  连接状态
     */
    private void pauseReadForBody(SelectionKey key, ConnectionState st) {
        synchronized (key) {
            if (!key.isValid()) {
                return;
            }
            if (DEBUG_STREAM) {
                System.err.println("[nio] pause-read remain=" + st.request.remainingFixedBody()
                        + " consumed=" + st.request.isBodyConsumed());
            }
            st.readCleared = true;
            key.interestOps(key.interestOps() & ~SelectionKey.OP_READ);
        }
        attachBodyPump(key, st);
    }

    /**
     * 给当前请求的体通道挂「消费出空位 → 事件循环补喂」回调（每请求一次，幂等）。
     *
     * <p>只能在事件循环线程调用（要往本分片的 {@code rearmReadQueues} 投递）。</p>
     *
     * @param key 选择键
     * @param st  连接状态
     */
    private void attachBodyPump(SelectionKey key, ConnectionState st) {
        BodyChannel channel = st.request.getBodyChannel();
        if (channel == null || st.bodyPumpAttached) {
            return;
        }
        st.bodyPumpAttached = true;
        channel.setOnSpaceAvailable(() -> {
            if (st.bodyPumpQueued) {
                return;
            }
            st.bodyPumpQueued = true;
            rearmReadQueues[st.shard].add(key);
            selectors[st.shard].wakeup();
        });
    }

    /**
     * worker 消费掉一段后挂回读兴趣（由 {@link BodyChannel#newStream()} 的消费侧回调触发）。
     *
     * @param key 选择键
     * @param st  连接状态
     */
    private void resumeReadForBody(SelectionKey key, ConnectionState st) {
        boolean changed = false;
        synchronized (key) {
            if (key.isValid() && st.readCleared) {
                if (DEBUG_STREAM) {
                    System.err.println("[nio] resume-read remain=" + st.request.remainingFixedBody());
                }
                st.readCleared = false;
                key.interestOps(key.interestOps() | SelectionKey.OP_READ);
                changed = true;
            }
        }
        if (changed) {
            selectors[st.shard].wakeup();
        }
    }

    /**
     * 事件循环线程：把读缓冲里残留的请求体字节补喂进通道，喂空则恢复读兴趣。
     *
     * @param key 选择键
     * @param st  连接状态
     */
    private void pumpBodyOnLoop(SelectionKey key, ConnectionState st) {
        ByteBuffer b = st.readBuf;
        if (b == null) {
            resumeReadForBody(key, st);
            return;
        }
        int r;
        b.flip();
        try {
            // 只把缓冲里的残留喂进通道，不读 socket（对端可能已经没有新数据了）
            r = st.request.feed(b);
        } catch (Exception e) {
            b.compact();
            closeConn(key, st);
            return;
        }
        b.compact();
        if (r < 0) {
            closeConn(key, st);
            return;
        }
        if (st.request.isBodyBackpressured()) {
            // 通道仍满：保持暂停，等消费方再次触发 onSpaceAvailable
            return;
        }
        resumeReadForBody(key, st);
    }

    private void handleRead(SelectionKey key) throws IOException {
        if (DEBUG_STREAM) {
            ConnectionState dst = (ConnectionState) key.attachment();
            if (dst != null && dst.request.isBodyStreamed()) {
                System.err.println("[nio] handleRead streamed consumed=" + dst.request.isBodyConsumed()
                        + " remain=" + dst.request.remainingFixedBody() + " inWorker=" + dst.inWorker
                        + " paused=" + dst.readCleared + " ops=" + key.interestOps());
            }
        }
        ConnectionState st = (ConnectionState) key.attachment();
        // 每个请求开始前把流式能力下发到请求对象（幂等赋值；AIO 不调用本方法）
        st.request.enableBodyStream(setting.isStreamBody(), setting.getStreamBodyThreshold());
        // 请求已在 worker 处理中:摘除读兴趣,避免事件循环空转与重复提交 worker;
        // 摘除动作与 worker 完成的挂回判定必须同锁，否则会交错成「刚摘掉兴趣、
        // worker 已判定无须挂回」，读兴趣永久丢失、连接停摆。
        // 例外：流式请求体——worker 正在消费体，事件循环**必须继续读**把字节喂进
        // BodyChannel（这正是「边收边处理」的语义），队列满时由 pauseReadForBody 摘兴趣。
        if (st.inWorker && !(st.request.isBodyStreamed() && !st.request.isBodyConsumed())) {
            synchronized (key) {
                if (st.inWorker) {
                    st.readCleared = true;
                    key.interestOps(0);
                    return;
                }
            }
        }
        // 懒分配读缓冲:空闲连接(未收发数据)不占用读缓冲,百万级空闲连接场景节省数十 GB 堆内存。
        // 缓冲大小跟随 setting.bufferSize; 区域由 setting.useDirectBuffer 决定:
        //   - 堆内(默认): GC 自动回收,便于 jmap/调试,适合低并发
        //   - 堆外: 不占 -Xmx,百万连接时堆只留连接元数据,代价是直接内存与调试难度
        ByteBuffer buf = st.readBuf;
        if (buf == null) {
            int size = Math.max(setting.getBufferSize(), MIN_READ_BUFFER_SIZE);
            buf = setting.isUseDirectBuffer() ? ByteBuffer.allocateDirect(size) : ByteBuffer.allocate(size);
            st.readBuf = buf;
        }
        // 管线兜底:解析中的定长体剩余量超当前缓冲时先扩容(只增不减;
        // 常规扩/缩容在 feed 之后按已解析请求状态统一决策,见 resizeReadBuffer)。
        // 目标容量须先按 maxReadBufferSize 截断,再与当前容量比较:体量超过上限的
        // 大请求(如 1MB)每轮 read 都会进入此处,若按「剩余量>容量」判定,会对已到
        // 上限的缓冲反复重配(每请求多次 256KB 分配+拷贝,实测 1MB 吞吐 -25%)。
        int pendingBody = st.request.remainingFixedBody();
        if (pendingBody > 0) {
            int cap = Math.max(setting.getMaxReadBufferSize(), Math.max(setting.getBufferSize(), MIN_READ_BUFFER_SIZE));
            int desired = Math.min(pendingBody, cap);
            if (desired > buf.capacity()) {
                buf = reallocateReadBuffer(buf, desired);
                st.readBuf = buf;
            }
        }
        int n = st.channel.read(buf);
        if (DEBUG_STREAM) {
            System.err.println("[nio] read n=" + n + " streamed=" + st.request.isBodyStreamed()
                    + " consumed=" + st.request.isBodyConsumed() + " inWorker=" + st.inWorker
                    + " paused=" + st.readCleared);
        }
        if (n < 0) {
            closeConn(key, st);
            return;
        }
        if (n == 0) {
            return;
        }
        // 探针: 数据到达服务端 (read() 返回, 落用户态缓冲)
        WriteProbe.received(n);
        buf.flip();
        // 探针: 请求开始解析 (feed() 之前)
        WriteProbe.entered(n);
        // 原地解析快路径:请求起点且行缓冲无残留时直接在读缓冲上解析,
        // 省掉「读缓冲 → 行缓冲」的一次整段拷贝;不满足条件回退通用路径(-2)
        int r = st.request.feedInPlace(buf);
        if (r == -2) {
            r = st.request.feed(buf);
        }        // 修复连接停滞:读缓冲一次 read 可能吞下整个请求(读缓冲 ≥ 请求头+体总长时),
        // feed 只消费行缓冲容量,剩余 body 字节仍滞留在读缓冲;若就此返回等待内核可读事件,
        // 而对端已在等响应、内核无新数据,该连接将永久停滞(实测 256KB 读缓冲 + 64KB 请求吞吐归零)。
        // 与 replayNextRequest 同口径:解析器还要数据(r==0)且读缓冲有残留时,继续从用户态缓冲消费。
        while (r == 0 && buf.hasRemaining()) {
            int before = buf.position();
            r = st.request.feed(buf);
            if (buf.position() == before) {
                break; // 防御:本轮无进展则交还事件循环等待新数据
            }
        }
        // 流式请求体：通道满导致读缓冲里还有没喂进去的字节时，先记下来，稍后暂停读。
        // 否则对端已把数据发完、不会再有可读事件，这些字节会永久滞留（实测 1 MiB 挂住）。
        boolean streamLeftover = r == 0 && st.request.isBodyStreamed()
                && !st.request.isBodyConsumed() && buf.hasRemaining();
        buf.compact(); // 保留未消费数据
        // 读缓冲自适应:此时请求头/体状态已明确,按建议值扩容或缩回默认尺寸
        // (连续大请求间不缩,避免每请求「缩了又扩」的重配/GC 开销)
        buf = resizeReadBuffer(st, buf);
        st.readBuf = buf;
        if (streamLeftover) {
            pauseReadForBody(key, st);
        }
        if (r == 1) {
            if (st.inWorker) {
                // 流式请求体：worker 已在 r==2 时派发过，体刚收完不能再派发一次
                return;
            }
            // 完整请求解析完成:派发 worker，但不再无条件摘除 OP_READ。
            //
            // 请求-响应式 HTTP 在 worker 处理期间通常没有新数据，保留读兴趣能让
            // 同一连接的下一条请求直接唤醒 Selector，省掉 worker 完成后的
            // rearm 入队 + wakeup 往返；若客户端流水线/批量发送，事件循环在
            // worker 在途时会走 handleRead 的 defer 分支摘兴趣，worker 完成
            // 后再挂回，语义与旧实现一致。
            st.inWorker = true;
            st.readCleared = false;
            // 内联快速路径按需启用(setting.isInlineDispatch=true 且非 SSL/WS):
            // 非阻塞 handler 事件循环线程内执行并同步写出,省虚拟线程提交 + Selector 唤醒
            // 一次 read 里已缓存多条请求时改走 worker：pipeline 循环可能很长，
            // 不能让事件循环线程被单条连接独占
            boolean pipelined = st.request.hasBufferedInput()
                    || (st.readBuf != null && st.readBuf.position() > 0);
            if (setting.isInlineDispatch() && sslContext == null && !pipelined
                    && !WebSocketProtocol.isUpgradeRequest(st.request)) {
                processRequestInline(st, key);
            } else {
                executor.submit(() -> processRequestDirectWrite(st, key));
            }
        } else if (r == 2) {
            // 流式请求体：头已就绪即派发 worker（handler 边读边处理），
            // 体由后续读事件继续喂进 BodyChannel；队列满则暂停读（背压）。
            st.inWorker = true;
            st.readCleared = false;
            // 本请求后续每一轮补喂都要靠这个回调：若只在「暂停时」才注册，
            // r==2 之后一次 read 可能已把大部分体读进缓冲但没人喂（实测 128 KiB 全落在缓冲里，
            // handler 饿死、连通对端 RST 都收不到）。
            attachBodyPump(key, st);
            executor.submit(() -> processRequestDirectWrite(st, key));
            // 先把本次 read 已落进缓冲的体就地喂进通道，避免残留搁浅
            if (st.readBuf != null && st.readBuf.position() > 0) {
                pumpBodyOnLoop(key, st);
            }
            if (st.request.isBodyBackpressured()) {
                pauseReadForBody(key, st);
            }
        } else if (r < 0) {
            closeConn(key, st);
        }
    }

    /**
     * 读缓冲自适应容量:按解析器建议只做「扩到够用」与「缩回默认」两个动作。
     *
     * <p>扩容依据 {@link NioServerRequest#growReadBufferHint()}(定长 BODY 态的
     * 剩余体量);缩容只看 {@link NioServerRequest#completedRequestBodySize()}——
     * 刚完成的请求 body 很小(≤ 默认缓冲)才缩回默认尺寸。BODY 尾部剩余量虽小
     * 但不缩(请求仍在消费),连续大请求之间也保持大缓冲,避免每请求重配。
     * 请求头未解析完(无建议)维持现状;扩容量受 {@code setting.maxReadBufferSize}
     * 约束,配置小于默认缓冲时按默认缓冲兜底(等效不扩容)。</p>
     *
     * @param st 连接状态
     * @param buf 当前读缓冲(write 模式,position 为 compact 后残留字节数)
     * @return 合适容量的读缓冲
     */
    private ByteBuffer resizeReadBuffer(ConnectionState st, ByteBuffer buf) {
        int defaultSize = Math.max(setting.getBufferSize(), MIN_READ_BUFFER_SIZE);
        int growHint = st.request.growReadBufferHint();
        if (growHint > buf.capacity()) {
            int cap = Math.max(setting.getMaxReadBufferSize(), defaultSize);
            int desired = Math.min(growHint, cap);
            return desired > buf.capacity() ? reallocateReadBuffer(buf, desired) : buf;
        }
        if (growHint < 0) {
            int doneSize = st.request.completedRequestBodySize();
            if (doneSize >= 0 && doneSize <= defaultSize && buf.capacity() > defaultSize) {
                return reallocateReadBuffer(buf, defaultSize);
            }
        }
        return buf;
    }

    /**
     * 换用新容量读缓冲,保留 write 模式下 [0, position) 的未消费残留
     * (pipeline 下一请求前缀),新缓冲维持同样的 write 模式状态。
     *
     * @param buf 旧读缓冲
     * @param size 新容量
     * @return 新读缓冲
     */
    private ByteBuffer reallocateReadBuffer(ByteBuffer buf, int size) {
        ByteBuffer nb = setting.isUseDirectBuffer() ? ByteBuffer.allocateDirect(size) : ByteBuffer.allocate(size);
        if (buf.position() > 0) {
            buf.flip();
            nb.put(buf);
        }
        return nb;
    }

    /**
     * 内联快速路径:事件循环线程直接执行 handler 链并同步写出。
     * <p>仅适用于非阻塞 handler(setting.inlineDispatch=true 且非 SSL/WS)。
     * 若单次 write 未写完(对端背压),剩余字节追加 pendingWrite 队列,
     * 由事件循环按既有 OP_WRITE 路径续写,不丢失数据。</p>
     * @param st 方法入参 st
     * @param key 键，不允许为 null
     */
    private void processRequestInline(ConnectionState st, SelectionKey key) {
        try {
            int depth = 0;
            boolean hasPending = false;
            // 循环期间始终摘除 OP_READ、保持 inWorker=true：一条连接上的 pipeline 请求
            // 必须严格串行处理，响应按 FIFO 入队，绝不并发调用 handler 或写 channel。
            while (true) {
                // Upgrade 需要切阻塞模式跑帧协议，不能在内联事件循环线程上执行
                if (WebSocketProtocol.isUpgradeRequest(st.request)) {
                    closeConn(key, st);
                    return;
                }
                NioServerResponse response = st.response();
                // 回调按连接缓存:捕获项只有 st 与 key(连接内不变),每请求重建纯属浪费。
                // 同一个实例同时实现字节数组直交接口,避免 complete() 为每条响应新建两个 ByteBuffer 包装。
                InlineWriter writer = st.inlineWriter;
                if (writer == null) {
                    writer = new InlineWriter(st, key);
                    st.inlineWriter = writer;
                }
                response.setAsyncWriter(writer);
                // 流式直写(SSE):入待写队列并受背压门限约束
                response.setStreamWriter(writer);
                // 响应头必须与实际生命周期一致：要关的连接不能对外宣称 keep-alive
                boolean keepAlive = shouldKeepAlive(st.request, response);
                response.setConnectionClose(!keepAlive);
                // 流式请求体：handler 可能只读一部分就返回，写出时要按「体是否读完」复判
                // Connection 头（此处只绑定请求，真正判定发生在头序列化时）。
                // 非流式请求显式解绑：连接上的响应对象跨请求复用，不能让上一条流式请求
                // 的绑定残留到下一条（那是靠「请求被 reset」维持的隐式不变量，不可依赖）。
                response.setBodyOwner(st.request.isBodyStreamed() ? st.request : null);
                try {
                    handleRequest(st.request, response);
                } catch (Exception e) {
                    log.debug("Inline handler failed: {}", e.getMessage());
                    if (!response.isCommitted()) {
                        response.sendError(500, "Internal Server Error");
                    }
                } finally {
                    response.complete();
                }
                // 请求头在 handleRequest 前后不变，复用上面的 keep-alive 判定，
                // 仅补判 handler 期间 channel 是否被关闭（channelClosed 单调 false→true）
                // SSE 例外：Connection: close 只约束「响应写完再关」，流式响应在
                // sseClose 之前必须保持连接（vite/http-proxy 等代理默认发 close，
                // 按普通响应断链会把第 1 帧之后的内容全部截断）。
                boolean sseStreaming = response.isSseStreaming();
                st.keepAlive = (keepAlive || sseStreaming) && !response.isChannelClosed();
                st.request.resetForNextRequest();
                // 响应字节已交付写队列，此刻归位实例供下一条请求复用
                recycle(st, response);
                depth++;
                if (sseStreaming) {
                    // 推流线程继续写这条连接，不能再处理 pipeline 里的后续请求：
                    // 否则普通响应会被写进进行中的 chunked 流里。保留 OP_READ 只为感知断链。
                    st.sseResponse = response;
                    break;
                }
                synchronized (st.writeQueue) {
                    hasPending = !st.writeQueue.isEmpty();
                }
                // 背压未写完、连接要关时停止重放；超长 pipeline 直接关闭，
                // 避免残留请求留在用户态缓冲里却只恢复 OP_READ
                if (depth >= MAX_PIPELINE_DEPTH) {
                    closeConn(key, st);
                    return;
                }
                if (!st.keepAlive || !running || st.closed.get() || hasPending) {
                    break;
                }
                int r = replayNextRequest(st);
                if (r < 0) {
                    closeConn(key, st);
                    return;
                }
                if (r == 0) {
                    break;
                }
                // r == 1：解析器已解出下一条请求，继续本连接串行处理
            }
            // 统一收尾：整个循环只入队一次，避免 rearm 在 pipeline 期间提前恢复 OP_READ
            if (hasPending) {
                pendingWriteQueues[st.shard].add(key);
                selectors[st.shard].wakeup();
            } else {
                finishAfterWrite(st, key);
            }
        } catch (Exception e) {
            log.warn("Inline worker failed: {}", e.getMessage(), e);
            closeConn(key, st);
        }
    }

    /**
     * 重放解析缓冲里已缓存的下一条 pipeline 请求；若单次 read 超过解析器 8KB 行缓冲，
     * 剩余字节还留在连接读缓冲中，需要一并续上。
     *
     * <p>调用前必须已 {@code resetForNextRequest()}，否则 COMPLETE 状态会重复处理上一条。</p>
     *
     * @param st 连接状态
     * @return 1=解出下一条完整请求；0=需要真正读 socket；-1=解析错误
     */
    private int replayNextRequest(ConnectionState st) {
        int r = st.request.feedBuffered();
        if (r == 0 && st.readBuf != null && st.readBuf.position() > 0) {
            // readBuf 处于 write 模式（handleRead 的 compact 之后），flip 后可读
            st.readBuf.flip();
            r = st.request.feed(st.readBuf);
            // 与 handleRead 同口径:残留字节属于当前请求 body 时继续消费,避免连接停滞
            while (r == 0 && st.readBuf.hasRemaining()) {
                int before = st.readBuf.position();
                r = st.request.feed(st.readBuf);
                if (st.readBuf.position() == before) {
                    break; // 防御:无进展则交还事件循环等待新数据
                }
            }
            st.readBuf.compact();
        }
        return r;
    }

    /**
     * 把响应对象归位以复用于下一条请求。
     *
     * <p>SSE 响应的生命周期会延续到 handler 返回之后（由 {@code sseClose} 收尾），
     * 此时重置会破坏仍在推送的流，因此直接丢弃缓存，让下一条请求取新实例。</p>
     *
     * @param st       连接状态
     * @param response 刚处理完的响应
     */
    private static void recycle(ConnectionState st, NioServerResponse response) {
        if (!response.resetForNextRequest()) {
            st.response = null;
        }
    }

    /**
     * 内联路径写出完成收尾：Keep-Alive 恢复 OP_READ 继续读，否则关闭连接。
     * <p>对照 {@link #handleWrite} 写完后的收尾语义。</p>
     *
     * @param st  连接状态
     * @param key 选择键
     */
    private void finishAfterWrite(ConnectionState st, SelectionKey key) {
        if (st.keepAlive && running) {
            key.interestOps(SelectionKey.OP_READ);
            st.readCleared = false;
            st.inWorker = false;
        } else {
            closeConn(key, st);
        }
    }

    /**
     * 虚拟线程直写完成后的收尾：只有读兴趣在 worker 在途期间被摘除过，
     * 才需要经分片队列挂回并唤醒 Selector；请求-响应式连接在读兴趣一直
     * 保持注册的情况下直接放行，省掉一次入队 + {@code wakeup()} 系统调用。
     *
     * @param st  连接状态
     * @param key 选择键
     */
    private void finishDirectWrite(ConnectionState st, SelectionKey key) {
        if (!st.keepAlive || !running) {
            // 交给事件循环统一走关闭分支，保持与旧路径一致的收尾位置
            rearmReadQueues[st.shard].add(key);
            selectors[st.shard].wakeup();
            return;
        }
        // 写出已完成后先发布 worker 结束状态。事件循环只有在看到 worker 仍在途时
        // 才会进入同一把 key 锁摘除 OP_READ；常规请求-响应路径 readCleared=false，
        // 直接走无锁快路径，避免每个响应都为读兴趣状态付一次 monitor enter。
        st.inWorker = false;
        if (!st.readCleared) {
            return;
        }
        synchronized (key) {
            if (!st.readCleared) {
                return;
            }
            st.readCleared = false;
        }
        rearmReadQueues[st.shard].add(key);
        selectors[st.shard].wakeup();
    }

    /** gathering write 一轮排空的结果:队列不足 2 段,未执行写出(调用方走单缓冲快路径)。 */
    private static final int DRAIN_GATHER_SKIPPED = -1;
    /** gathering write 一轮排空的结果:队列已全部写尽。 */
    private static final int DRAIN_GATHER_DONE = 0;
    /** gathering write 一轮排空的结果:队首缓冲仍有剩余,需 OP_WRITE 续写。 */
    private static final int DRAIN_GATHER_PARTIAL = 1;
    /** gathering write 一轮排空的结果:通道异常,连接已由本方法关闭。 */
    private static final int DRAIN_GATHER_CLOSED = 2;

    /**
     * 对待写队列做一次 gathering write(vectored write)。
     *
     * <p>大响应在 {@code COMBINE_THRESHOLD} 之上走「头体分离」入队(省一次全量拷贝),
     * pipeline 下队列里还可能排着多条响应。逐段 {@code channel.write} 每段一次内核态
     * 往返,Windows 上成本显著;这里把队列内全部缓冲用一次 {@code channel.write(ByteBuffer[])}
     * 按序写出——部分写出(对端背压)时内核按序推进各缓冲位置,与逐段写的续写语义一致。</p>
     *
     * <p>必须在持有 {@code st.writeQueue} 锁时调用;{@code IOException} 向调用方传播,
     * 由各调用方按原语义收尾(关闭连接或上抛事件循环)。</p>
     *
     * @param st  连接状态
     * @param key 选择键
     * @return 结果常量:SKIPPED/DONE/PARTIAL/CLOSED 之一
     * @throws IOException 通道写失败
     */
    private int drainGathered(ConnectionState st, SelectionKey key) throws IOException {
        if (st.writeQueue.size() < 2) {
            return DRAIN_GATHER_SKIPPED;
        }
        ByteBuffer[] gather = st.writeQueue.toArray(new ByteBuffer[0]);
        long w = st.channel.write(gather);
        // 探针: 实际 socket write 时刻(一次 gather 写出的总字节数)
        WriteProbe.written((int) w);
        if (w < 0) {
            closeConn(key, st);
            return DRAIN_GATHER_CLOSED;
        }
        st.pendingWriteBytes -= w;
        // 按序出队已写尽的缓冲并归还合并缓冲池;首个未写尽的留在队首等待续写
        while (!st.writeQueue.isEmpty()) {
            ByteBuffer head = st.writeQueue.peek();
            if (head.hasRemaining()) {
                return DRAIN_GATHER_PARTIAL;
            }
            st.writeQueue.poll();
            st.recycleCombineBuffer(head);
        }
        return DRAIN_GATHER_DONE;
    }

    /**
     * 事件循环线程同步写缓冲队列;写不完整时交由 OP_WRITE 续写
     * @param st 方法入参 st
     * @param key 键，不允许为 null
     */
    private void flushInlineWrite(ConnectionState st, SelectionKey key) {
        synchronized (st.writeQueue) {
            while (true) {
                ByteBuffer bb = st.writeQueue.peek();
                if (bb == null) {
                    break;
                }
                try {
                    // 多段缓冲(大响应头体分离、pipeline 多响应)合并为一次系统调用
                    int g = drainGathered(st, key);
                    if (g == DRAIN_GATHER_CLOSED || g == DRAIN_GATHER_PARTIAL) {
                        return;
                    }
                    if (g == DRAIN_GATHER_DONE) {
                        continue;
                    }
                    int w = st.channel.write(bb);
                    // 探针: 实际 socket write 时刻
                    WriteProbe.written(w);
                    if (w < 0) {
                        closeConn(key, st);
                        return;
                    }
                    st.pendingWriteBytes -= w;
                    if (bb.hasRemaining()) {
                        return;
                    }
                } catch (IOException e) {
                    closeConn(key, st);
                    return;
                }
                st.writeQueue.poll();
                st.recycleCombineBuffer(bb);
            }
        }
    }

    /**
     * worker(虚拟线程)执行 handler 链后,由 worker 线程直接同步写出(直写路径)。
     * <p>与内联路径({@link #processRequestInline})相比:直写让 socket 写调用在 12 核虚拟线程上并行执行,
     * 而非全部串行在 2 个事件循环线程上(Windows 上限),显著提升多核吞吐。</p>
     * <p>线程安全:与事件循环 {@link #handleWrite} 共用 st.writeQueue 同一把锁排空,
     * worker 只操作 writeQueue + rearmReadQueues(仅入队),interestOps 仍只由事件循环修改。</p>
     * @param st 方法入参 st
     * @param key 键，不允许为 null
     */
    private void processRequestDirectWrite(ConnectionState st, SelectionKey key) {
        try {
            int depth = 0;
            boolean allWritten = true;
            // 与内联路径同一套 pipeline 语义：一条连接只有一个 worker 串行处理，
            // 响应按 FIFO 入队并同步排空，保证 HTTP/1.1 要求的响应顺序。
            while (true) {
                // WebSocket 升级:回退到虚拟线程帧协议处理
                if (WebSocketProtocol.isUpgradeRequest(st.request)) {
                    key.cancel();
                    st.channel.configureBlocking(true);
                    handleWebSocketUpgrade(st.channel, st.request);
                    closeConn(key, st);
                    return;
                }
                NioServerResponse response = st.response();
                // 写出回调按连接缓存，避免每条请求新建 lambda / ByteBuffer 包装
                DirectWriter writer = st.directWriter;
                if (writer == null) {
                    writer = new DirectWriter(st, key);
                    st.directWriter = writer;
                }
                response.setAsyncWriter(writer);
                // 流式直写(SSE):worker 线程排空队列;排不完交由事件循环 OP_WRITE 续写
                response.setStreamWriter(writer);
                // 响应头必须与实际生命周期一致：要关的连接不能对外宣称 keep-alive
                boolean keepAlive = shouldKeepAlive(st.request, response);
                response.setConnectionClose(!keepAlive);
                // 流式请求体：handler 可能只读一部分就返回，写出时要按「体是否读完」复判
                // Connection 头（此处只绑定请求，真正判定发生在头序列化时）。
                // 非流式请求显式解绑：连接上的响应对象跨请求复用，不能让上一条流式请求
                // 的绑定残留到下一条（那是靠「请求被 reset」维持的隐式不变量，不可依赖）。
                response.setBodyOwner(st.request.isBodyStreamed() ? st.request : null);
                try {
                    handleRequest(st.request, response);
                } catch (Exception e) {
                    log.warn("Request handling failed: {}", e.getMessage(), e);
                    if (!response.isCommitted()) {
                        response.sendError(500, "Internal Server Error");
                    }
                } finally {
                    response.complete();
                }
                // 请求头在 handleRequest 前后不变，复用上面的 keep-alive 判定，
                // 仅补判 handler 期间 channel 是否被关闭（channelClosed 单调 false→true）
                // SSE 例外：Connection: close 只约束「响应写完再关」，流式响应在
                // sseClose 之前必须保持连接，否则第 1 帧之后的内容会被截断。
                boolean sseStreaming = response.isSseStreaming();
                // 流式请求体：体未消费完时不能复用连接（残体还在 socket 上，复用会被当成
                // 下一条请求），也不重置请求对象——closeConn 收尾还要用。
                boolean bodyLeft = st.request.isBodyStreamed() && !st.request.isBodyConsumed();
                st.keepAlive = (keepAlive || sseStreaming) && !response.isChannelClosed() && !bodyLeft;
                if (!bodyLeft) {
                    st.request.resetForNextRequest();
                }
                // 直写:worker 线程同步排空 writeQueue(与事件循环 handleWrite 同锁)。
                // 未写完(对端背压)时剩余字节交由事件循环 OP_WRITE 续写。
                boolean written;
                synchronized (st.writeQueue) {
                    written = drainWriteQueue(st, key);
                }
                if (!written) {
                    // 背压：剩余 pipeline 请求字节在用户态缓冲里，退出循环后 socket 不会再有
                    // 读事件，会永久挂死。worker 是虚拟线程，在此短暂同步等待并重试排空，
                    // 全程单连接严格串行，不提交并发任务（否则响应会串位）。
                    for (int k = 0; k < 500 && !written; k++) {
                        java.util.concurrent.locks.LockSupport.parkNanos(100_000L);
                        synchronized (st.writeQueue) {
                            written = drainWriteQueue(st, key);
                        }
                    }
                    if (!written) {
                        closeConn(key, st);
                        return;
                    }
                }
                // 响应字节已入队(队列持有各自的 byte[]),此刻归位实例供下一条请求复用
                recycle(st, response);
                depth++;
                allWritten = true;
                if (sseStreaming) {
                    // 推流线程继续写这条连接，不能再处理后续 pipeline 请求。
                    // 必须挂上 sseResponse：这条连接的对端断开是由事件循环读到 EOF 后
                    // closeConn 收尾的，而响应对象已不在 st.response 里（recycle 已丢弃），
                    // 只有这里留的引用才能把「对端已消失」告知推流/保活线程。
                    st.sseResponse = response;
                    break;
                }
                if (depth >= MAX_PIPELINE_DEPTH) {
                    // 超长 pipeline 视为滥用，明确关闭而不是静默挂住
                    closeConn(key, st);
                    return;
                }
                if (!st.keepAlive || !running || st.closed.get()) {
                    break;
                }
                int r = replayNextRequest(st);
                if (r < 0) {
                    closeConn(key, st);
                    return;
                }
                if (r == 0) {
                    break;
                }
            }
            // 整个循环只入队一次，避免 rearm 在 pipeline 期间提前恢复 OP_READ
            if (allWritten) {
                finishDirectWrite(st, key);
            } else {
                // 响应未写完：写队列排空前绝不能再读下一帧（单连接串行），
                // 读兴趣若还在注册态就先摘掉，等 handleWrite 排空后统一挂回。
                synchronized (key) {
                    if (!st.readCleared) {
                        st.readCleared = true;
                        key.interestOps(0);
                    }
                }
                pendingWriteQueues[st.shard].add(key);
                selectors[st.shard].wakeup();
            }
        } catch (Exception e) {
            log.warn("DirectWrite worker failed: {} -> {}", e.getClass().getSimpleName(), e.getMessage(), e);
            closeConn(key, st);
        }
    }

    /**
     * 排空 writeQueue 至写满或清空。
     * <p>必须在持有 st.writeQueue 锁的情况下调用(与事件循环 handleWrite 互斥)。
     * 返回 true 表示已全部写出,false 表示 socket 缓冲已满仍有剩余(需 OP_WRITE 续写)。</p>
     *
     * @param st  连接状态
     * @param key 选择键
     * @return true 全部写完,false 未写完
     */
    private boolean drainWriteQueue(ConnectionState st, SelectionKey key) {
        while (true) {
            ByteBuffer bb = st.writeQueue.peek();
            if (bb == null) {
                return true;
            }
            try {
                // 多段缓冲(大响应头体分离、pipeline 多响应)合并为一次系统调用
                int g = drainGathered(st, key);
                if (g == DRAIN_GATHER_CLOSED) {
                    return true;
                }
                if (g == DRAIN_GATHER_PARTIAL) {
                    return false;
                }
                if (g == DRAIN_GATHER_DONE) {
                    continue;
                }
                int w = st.channel.write(bb);
                // 探针: 实际 socket write 时刻
                WriteProbe.written(w);
                if (w < 0) {
                    closeConn(key, st);
                    return true;
                }
                st.pendingWriteBytes -= w;
                if (bb.hasRemaining()) {
                    return false;
                }
            } catch (IOException e) {
                closeConn(key, st);
                return true;
            }
            st.writeQueue.poll();
            st.recycleCombineBuffer(bb);
        }
    }

    /**
     * 处理写入
     * @param key 键，不允许为 null
     * @return 返回值
     * @throws IOException 异常
    */
    private void handleWrite(SelectionKey key) throws IOException {
        ConnectionState st = (ConnectionState) key.attachment();
        // 与 worker 的 asyncWriter 共用同一把锁排空队列:
        // ArrayDeque 扩容时内部数组引用被替换,事件循环线程若无锁 peek/poll,
        // 可能与 worker 的 synchronized add 并发读到旧数组/撕裂状态,
        // 造成响应丢失 → 连接静默挂起 → 客户端超时(间歇性 0.4%~0.01% 失败)。
        synchronized (st.writeQueue) {
            while (true) {
                ByteBuffer bb = st.writeQueue.peek();
                if (bb == null) {
                    break;
                }
                // 多段缓冲(大响应头体分离、pipeline 多响应)合并为一次系统调用
                int g = drainGathered(st, key);
                if (g == DRAIN_GATHER_CLOSED || g == DRAIN_GATHER_PARTIAL) {
                    return;
                }
                if (g == DRAIN_GATHER_DONE) {
                    continue;
                }
                int w = st.channel.write(bb);
                // 探针: 实际 socket write 时刻
                WriteProbe.written(w);
                if (w < 0) {
                    closeConn(key, st);
                    return;
                }
                st.pendingWriteBytes -= w;
                if (bb.hasRemaining()) {
                    // 未写完,等待下次 OP_WRITE
                    return;
                }
                st.writeQueue.poll();
                st.recycleCombineBuffer(bb);
            }
        }
        // 写完:Keep-Alive 则重新注册 OP_READ,否则关闭
        if (st.keepAlive && running) {
            key.interestOps(SelectionKey.OP_READ);
            st.readCleared = false;
            st.inWorker = false;
        } else {
            closeConn(key, st);
        }
    }

    /**
     * 关闭Conn
     * @param key 键，不允许为 null
     * @param st 方法入参 st
     */
    private void closeConn(SelectionKey key, ConnectionState st) {
        if (DEBUG_STREAM) {
            System.err.println("[nio] closeConn streamed=" + st.request.isBodyStreamed()
                    + " consumed=" + st.request.isBodyConsumed() + " closed=" + st.closed.get());
        }
        // 流式请求体：唤醒可能阻塞在 read() 上的 worker，避免连接关闭后 worker 永久 park
        st.request.failBodyStream(new java.io.IOException("连接已关闭"));
        if (!st.closed.compareAndSet(false, true)) {
            return;
        }
        try {
            key.cancel();
        } catch (Exception e) {
            log.debug("[nio] 操作失败，已忽略: {}", e.getMessage());
        }
        closeQuietly(st.channel);
        // 流式响应(SSE)没有 handler 收尾，必须在这里通知响应对象「对端已消失」：
        // 生产者/保活线程靠 isChannelClosed() 判断退出，漏掉这一步会让每条断开的
        // SSE 连接永久残留一个线程 + 一个任务监听器（每写一帧都往死连接推全量快照）。
        NioServerResponse sse = st.sseResponse;
        if (sse != null) {
            st.sseResponse = null;
            sse.markChannelClosed();
        }
        // 连接预算必须与 tryAcquireConnection() 严格配对，且只释放一次：
        // 一条连接可能被「读结束 / 写结束 / 异常 / stop()」多条路径关闭，用标志位保证幂等。
        if (st.budgetAcquired) {
            st.budgetAcquired = false;
            releaseConnection();
        }
    }

    /**
     * 连接状态:非阻塞通道 + 增量解析器 + 读缓冲 + 待写队列
     */
    private static final class ConnectionState {
        final SocketChannel channel;
        final NioServerRequest request;
        // 每连接读缓冲:首次收到数据时懒分配(空闲连接 0 占用,百万级空闲连接省数十 GB),
        // 连接生命周期内复用同一缓冲,无跨连接共享风险;
        // 32KB 减少大请求体场景下的 read 系统调用次数,小请求场景无额外开销(仅按需 flip)
        ByteBuffer readBuf;
        // 实测 ArrayDeque + synchronized 在 1000/2000 并发下吞吐最高(3876/2430 RPS),
        // 无锁队列 + pendingWrites 因多一轮 select 循环反而降低吞吐
        final java.util.Deque<ByteBuffer> writeQueue = Wraps.deque();
        /**
         * 待写队列中尚未写出的字节数(受 {@link #writeQueue} 监视器保护)。
         *
         * <p>用于实施 {@link ServerSetting#getMaxPendingWriteBytes()} 背压门限:
         * 慢客户端不读响应时,流式(SSE)生产者会持续入队,该计数随之增长;
         * 超过门限即判定为慢消费者并关闭连接,避免堆内存无界膨胀。</p>
         */
        long pendingWriteBytes;
        boolean keepAlive = true;
        /**
         * 是否有 worker 在途。事件循环与 worker 都会读写，必须 volatile：
         * 事件循环看到陈旧的 false 会把下一帧与在途 worker 并发处理，
         * 造成响应串位（旧实现只由事件循环线程写，无此要求）。
         */
        volatile boolean inWorker = false;
        /**
         * worker 在途期间是否因新数据到达而摘除过读兴趣。
         *
         * <p>不在派发时无条件摘兴趣：请求-响应式连接在 worker 处理期间通常
         * 没有新数据，保持 OP_READ 可让下一条请求直接唤醒 Selector，省掉
         * worker 完成后的 rearm 入队 + wakeup。只有真的在途到达数据时才
         * 摘兴趣，并在 worker 完成后挂回。</p>
         */
        volatile boolean readCleared = false;
        /**
         * 是否已把「重喂请求体残留」的任务投递给事件循环（避免重复入队）。
         */
        volatile boolean bodyPumpQueued = false;
        /**
         * 是否已给本请求的体通道挂过补喂回调（每请求一次）。
         */
        boolean bodyPumpAttached = false;
        /**
         * 连接关闭标志(幂等关闭):closeConn 可能被事件循环、worker 与背压路径并发调用,
         * 若不判重会重复递减 activeConnections,导致连接数上限被提前耗尽。
         */
        final java.util.concurrent.atomic.AtomicBoolean closed =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        /**
         * 是否已占用连接预算（保证 {@code releaseConnection()} 幂等）
         */
        boolean budgetAcquired = true;
        /**
         * 所属分片索引(决定注册到哪个 Selector 与写队列)
         */
        int shard = 0;

        /**
         * 每连接复用的响应对象。
         *
         * <p>keep-alive 下同一连接会连续处理成千上万条请求，原先每条请求都新建一个
         * {@link NioServerResponse}（实测占全部申请的 5.4%）。响应对象只承载「一条响应
         * 的可变状态」，处理完即由 {@link NioServerResponse#resetForNextRequest()} 归位，
         * 所以按连接持有是安全且零共享的。</p>
         *
         * <p>懒创建：只处理过一次请求的连接才分配。</p>
         */
        NioServerResponse response;

        /**
         * 内联路径的写出回调（连接级复用）。
         *
         * <p>原先每条请求都新建两个 lambda（实测合计占全部申请的 5.3%）。它们的捕获项
         * 只有本连接状态与所属 SelectionKey，两者在连接生命周期内都不变，因此可以
         * 在首次使用时创建一次。同一个实例还实现了字节数组直交接口，供
         * {@code NioServerResponse#complete()} 跳过 ByteBuffer 包装。</p>
         */
        InlineWriter inlineWriter;

        /**
         * worker 直写路径的写出回调（连接级复用），语义见 {@link DirectWriter}。
         */
        DirectWriter directWriter;

        /**
         * 当前连接上仍在推送的 SSE 响应。
         *
         * <p>SSE 响应的生命周期跨越 handler：handler 返回后由推流线程继续写帧，
         * 直到 {@code sseClose()} 才结束。连接因此不能按普通响应回收，也不能
         * 在 handler 收尾时按 {@code Connection: close} 断开。这里保留一份引用，
         * 写出回调据此判断「流已收尾 → 关闭连接」，避免流结束后 socket 悬挂。</p>
         *
         * <p>写线程（worker）赋值、推流线程读取，故为 volatile。</p>
         */
        volatile NioServerResponse sseResponse;

        /**
         * 头体合并缓冲（连接级复用）。
         *
         * <p>echo 类小响应每请求都要一个「头+体」合并缓冲，原先每次 {@code ByteBuffer.allocate}
         * 新建（实测占全部申请的 6.8%）。这里按连接保留一块，用完后归还。</p>
         *
         * <p><b>安全前提</b>：入队的 {@code ByteBuffer} 在 {@code flip()} 之后只被
         * {@code channel.write} 读取，不会再写入；只有该缓冲彻底出队（写尽）后才会归还，
         * 因此同一块内存不会被两条待写响应同时使用。归还点见
         * {@code flushInlineWrite}/{@code drainWriteQueue} 的 poll 分支。</p>
         */
        ByteBuffer combineBuffer;

        /**
         * 当前已借出、仍在待写队列中的合并缓冲（归还判定用）。
         */
        ByteBuffer borrowedCombine;

        /**
         * Connection State
         * @param channel 参数
         * @param charset 字符串
         * @param maxRequestSize 长整数
         * @return 返回值
        */
        ConnectionState(SocketChannel channel, long maxRequestSize, String charset) {
            this.channel = channel;
            this.request = new NioServerRequest(channel, maxRequestSize, charset);
        }

        /**
         * 取得本连接复用的响应对象（首次调用时创建）。
         *
         * @return 已归位的响应对象
         */
        NioServerResponse response() {
            NioServerResponse r = response;
            if (r == null) {
                r = new NioServerResponse(channel);
                response = r;
            }
            return r;
        }

        /**
         * 取得一块可容纳 {@code total} 字节的合并缓冲（优先复用连接上的那块）。
         *
         * <p>复用的前提是这块缓冲此刻不在待写队列里——归还点保证它写尽之后才回到
         * {@link #combineBuffer}，因此这里拿到的一定是空闲缓冲。容量不足时按需扩容，
         * 旧缓冲交由 GC。</p>
         *
         * @param total 需要的字节数
         * @return 已 {@code clear()} 的缓冲
         */
        ByteBuffer takeCombineBuffer(int total) {
            ByteBuffer buf = combineBuffer;
            if (buf == null || buf.capacity() < total) {
                buf = ByteBuffer.allocate(total);
            } else {
                // 从空闲位取出：置空表示「已借出」，避免下一条响应拿到仍在队列里的同一块
                combineBuffer = null;
            }
            borrowedCombine = buf;
            buf.clear();
            return buf;
        }

        /**
         * 出队的缓冲若是刚借出的那块合并缓冲，就归还到空闲位以便下一条响应复用。
         *
         * <p>用引用相等判定：只有 {@link #takeCombineBuffer} 返回的实例才会命中，
         * 响应头/体各自的 {@code ByteBuffer}（由 {@code wrap} 产生）不会误归还。</p>
         *
         * @param drained 刚从待写队列出队的缓冲
         */
        void recycleCombineBuffer(ByteBuffer drained) {
            if (drained == borrowedCombine) {
                combineBuffer = borrowedCombine;
                borrowedCombine = null;
            }
        }
    }

    /**
     * 处理连接(SSL 回退路径):阻塞读 + feed() 增量解析,支持 Keep-Alive。
     * 普通 HTTP 走事件循环派发(processRequestDirectWrite);SSL 通道无法注册 Selector,回退此处。
     * @param channel 方法入参 channel
     */
    private void handleConnection(SocketChannel channel) {
        try {
            NioServerRequest request = new NioServerRequest(channel,
                    setting.getMaxRequestSize(), setting.getCharset());
            // 每条连接复用一个响应对象(阻塞路径串行处理,复用无并发风险)
            NioServerResponse response = new NioServerResponse(channel);
            // 懒分配:首次读到数据才分配 16KB,避免空闲连接预占内存
            ByteBuffer readBuf = null;
            // 一次阻塞 read 可能把多条 pipeline 请求一起读进解析缓冲：先重放完缓存的
            // 完整请求再读 socket，否则剩余请求会因无新数据到达而永久挂死。
            boolean replayPending = false;
            while (running && channel.isConnected()) {
                int r;
                if (replayPending) {
                    r = request.feedBuffered();
                    if (r == 0 && readBuf != null && readBuf.position() > 0) {
                        readBuf.flip();
                        r = request.feed(readBuf);
                        readBuf.compact();
                    }
                    // 只有解出完整请求才继续重放；半包必须回到阻塞读等新数据
                    replayPending = (r == 1);
                } else {
                    if (readBuf == null) {
                        readBuf = ByteBuffer.allocate(16384);
                    }
                    int n = channel.read(readBuf);
                    if (n < 0) {
                        break; // 对端关闭
                    }
                    if (n == 0) {
                        continue;
                    }
                    readBuf.flip();
                    r = request.feed(readBuf);
                    readBuf.compact();
                }
                if (r == 0) {
                    continue; // 还需更多数据
                }
                if (r < 0) {
                    break; // 解析错误
                }
                // WebSocket 升级：Upgrade: websocket 时切换为帧协议
                if (WebSocketProtocol.isUpgradeRequest(request)) {
                    handleWebSocketUpgrade(channel, request);
                    break;
                }
                try {
                    handleRequest(request, response);
                } catch (Exception e) {
                    log.warn("Request handling failed: {}", e.getMessage(), e);
                    if (!response.isCommitted()) {
                        response.sendError(500, "Internal Server Error");
                    }
                } finally {
                    response.complete();
                }
                // Keep-Alive 判断
                if (!shouldKeepAlive(request, response)) {
                    break;
                }
                request.resetForNextRequest();
                // 下一条可能已在同一批字节里，先走重放分支
                replayPending = true;
                if (!response.resetForNextRequest()) {
                    // SSE 等长生命周期响应：不复用，下次循环取新实例
                    response = new NioServerResponse(channel);
                }
            }
        } catch (Exception e) {
            log.debug("Connection handling failed: {}", e.getMessage());
        } finally {
            closeQuietly(channel);
            // SSL 回退路径的连接同样占用了连接预算，必须归还（closeConn 不经过这里）。
            // 与 handleAccept 中的握手失败分支互斥：后者只在 handleConnection 尚未进入时触发。
            releaseConnection();
        }
    }

    // ==================== WebSocket 支持 ====================

    /**
     * 处理 WebSocket 升级：握手后进入帧循环，按主题分发消息。
     * @param channel 方法入参 channel
     * @param request 请求，不允许为 null
     */
    private void handleWebSocketUpgrade(SocketChannel channel, NioServerRequest request) {
        OutputStream out = null;
        try {
            String key = request.getHeader("Sec-WebSocket-Key");
            if (key == null) {
                return;
            }
            // RFC 6455 握手响应
            String accept = WebSocketProtocol.computeAccept(key);
            ByteBuffer handshake = ByteBuffer.wrap(WebSocketProtocol.handshakeResponse(accept));
            while (handshake.hasRemaining()) {
                channel.write(handshake);
            }
            InputStream in = Channels.newInputStream(channel);
            out = Channels.newOutputStream(channel);
            WebSocketUpgradeHandler upgradeHandler = findWebSocketUpgradeHandler(request);
            if (upgradeHandler != null) {
                WsConnection upgradeConn = new WsConnection(out);
                wsConnections.add(upgradeConn);
                NioWebSocketSession session = new NioWebSocketSession(request, in, out);
                try {
                    upgradeHandler.handleWebSocket(request, session);
                } catch (Exception e) {
                    log.debug("WebSocket handler failed: {}", e.getMessage());
                } finally {
                    session.close("done");
                    wsConnections.remove(upgradeConn);
                }
                return;
            }
            WsConnection conn = new WsConnection(out);
            wsConnections.add(conn);
            try {
                while (running && channel.isConnected()) {
                    WebSocketProtocol.Frame frame = WebSocketProtocol.readFrame(in);
                    if (frame == null) {
                        break; // 对端关闭
                    }
                    switch (frame.opcode()) {
                        case 0x8 -> { // close：回发关闭帧
                            out.write(WebSocketProtocol.closeFrame("bye"));
                            out.flush();
                            return;
                        }
                        case 0x9 -> { // ping -> pong
                            out.write(WebSocketProtocol.pongFrame());
                            out.flush();
                        }
                        case 0x1, 0x2 -> dispatchWsMessage(frame, conn); // 文本/二进制
                        default -> { // 其他控制帧忽略
                        }
                    }
                }
            } finally {
                wsConnections.remove(conn);
            }
        } catch (IOException e) {
            log.debug("WebSocket 连接结束: {}", e.getMessage());
        } finally {
            if (out != null) {
                try {
                    out.flush();
                } catch (IOException e) {
                    log.debug("[nio] 关闭连接失败，已忽略: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 查找接管本次升级的 WebSocket 处理器（过滤器形式注册，按启用状态与路径匹配）。
     *
     * @param request 升级请求
     * @return 命中的处理器；没有时返回 null，走兼容的主题分发
     */
    private WebSocketUpgradeHandler findWebSocketUpgradeHandler(ServerRequest request) {
        for (ServerFilter filter : getFilters()) {
            if (!(filter instanceof WebSocketUpgradeHandler handler) || !filter.isEnabled()) {
                continue;
            }
            try {
                if (handler.supportsWebSocket(request)) {
                    return handler;
                }
            } catch (Exception e) {
                log.debug("WebSocket handler support check failed: {}", e.getMessage());
            }
        }
        return null;
    }

    /**
     * 按主题分发 WebSocket 消息（{@code topic\nbody} 约定，与 JdkWebSocketServer 一致）。
     * @param frame 方法入参 frame
     * @param conn 连接，不允许为 null
     */
    private void dispatchWsMessage(WebSocketProtocol.Frame frame, WsConnection conn) {
        String text = new String(frame.payload(), StandardCharsets.UTF_8);
        String topic = "default";
        String body = text;
        int idx = text.indexOf('\n');
        if (idx > 0) {
            topic = text.substring(0, idx).trim();
            body = text.substring(idx + 1);
        } else if (idx == 0) {
            body = text.substring(1);
        }
        List<ServerHandler> handlers = wsTopicHandlers.get(topic);
        if (handlers == null) {
            handlers = wsTopicHandlers.get("default");
        }
        if (handlers == null) {
            return;
        }
        for (ServerHandler handler : handlers) {
            WsServerRequest wsRequest = new WsServerRequest(topic, body);
            WsServerResponse wsResponse = new WsServerResponse(conn);
            try {
                handler.handle(wsRequest, wsResponse);
            } catch (Exception e) {
                log.warn("WebSocket handler error: {}", e.getMessage(), e);
            }
            if (wsResponse.getResult() != null) {
                conn.send(wsResponse.getResult().toString());
            }
        }
    }

    /**
     * 订阅指定主题的 WebSocket 消息。
     *
     * @param topic   主题
     * @param handler 消息处理器
     * @return 当前服务器实例
     */
    public NioHttpServer onSubscribe(String topic, ServerHandler handler) {
        wsTopicHandlers.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(handler);
        return this;
    }

    /**
     * 向指定主题广播消息。
     *
     * @param topic   主题
     * @param payload 消息内容
     */
    public void publish(String topic, String payload) {
        String message = topic + "\n" + payload;
        byte[] frame = WebSocketProtocol.textFrame(message);
        for (WsConnection conn : wsConnections) {
            conn.sendRaw(frame);
        }
    }

    /**
     * 注册Bean
     */
    @Override
    public NioHttpServer registerBean(Object handler) {
        super.registerBean(handler);
        if (handler == null) {
            return this;
        }
        // 扫描 @OnMessage 注解方法注册为 WebSocket 主题处理器
        for (Method method : handler.getClass().getDeclaredMethods()) {
            if (method.isAnnotationPresent(OnMessage.class)) {
                ClassUtils.setAccessible(method);
                OnMessage ann = method.getAnnotation(OnMessage.class);
                String topic = ann.value();
                if (StringUtils.isEmpty(topic)) {
                    topic = "default";
                }
                wsTopicHandlers.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>())
                        .add(createWsMessageHandler(handler, method));
            }
        }
        return this;
    }

    /**
     * 构建基于 {@code @OnMessage} 注解方法的处理器。
     * @param bean 方法入参 bean
     * @param method 方法，不允许为 null
     * @return 服务端处理器 对象
     */
    private ServerHandler createWsMessageHandler(Object bean, Method method) {
        return (request, response) -> {
            try {
                Class<?>[] paramTypes = method.getParameterTypes();
                Object[] args = new Object[paramTypes.length];
                String body = request.getBodyString();
                for (int i = 0; i < paramTypes.length; i++) {
                    Class<?> type = paramTypes[i];
                    if (type == ServerRequest.class) {
                        args[i] = request;
                    } else if (type == ServerResponse.class) {
                        args[i] = response;
                    } else if (type == String.class) {
                        args[i] = body;
                    } else if (type == byte[].class) {
                        args[i] = body != null ? body.getBytes(setting.getCharset()) : null;
                    } else {
                        throw new IllegalArgumentException("Unsupported param: " + type.getName());
                    }
                }
                Object result = ReflectUtils.invoke(bean, method.getName(), method.getReturnType(),
                        method.getParameterTypes(), args);
                if (result != null) {
                    response.setResult(result);
                }
            } catch (Exception e) {
                if (!response.isEnded()) {
                    response.sendError(500, "Internal Server Error");
                }
            }
        };
    }

    // ==================== WebSocket 内部类 ====================

    /**
     * 协议处理器接管后的 WebSocket 会话：阻塞读帧、线程安全写帧，自动处理 ping/close。
     */
    private static final class NioWebSocketSession implements WebSocketSession {
        private final ServerRequest request;
        private final InputStream in;
        private final OutputStream out;
        private volatile boolean open = true;

        NioWebSocketSession(ServerRequest request, InputStream in, OutputStream out) {
            this.request = request;
            this.in = in;
            this.out = out;
        }

        @Override
        public String getUri() {
            return request.getUri();
        }

        @Override
        public String getHeader(String name) {
            return request.getHeader(name);
        }

        @Override
        public void sendText(String text) throws IOException {
            if (!open) {
                throw new IOException("WebSocket 会话已关闭");
            }
            byte[] frame = WebSocketProtocol.textFrame(text);
            synchronized (out) {
                out.write(frame);
                out.flush();
            }
        }

        @Override
        public String readText() throws IOException {
            while (open) {
                WebSocketProtocol.Frame frame = WebSocketProtocol.readFrame(in);
                if (frame == null) {
                    open = false;
                    return null;
                }
                switch (frame.opcode()) {
                    case 0x8 -> {
                        sendControl(WebSocketProtocol.closeFrame("bye"));
                        open = false;
                        return null;
                    }
                    case 0x9 -> sendControl(WebSocketProtocol.pongFrame());
                    case 0x1, 0x2 -> {
                        return new String(frame.payload(), StandardCharsets.UTF_8);
                    }
                    default -> {
                        // 其他控制帧忽略
                    }
                }
            }
            return null;
        }

        private void sendControl(byte[] frame) {
            try {
                synchronized (out) {
                    out.write(frame);
                    out.flush();
                }
            } catch (IOException e) {
                log.debug("[nio] WebSocket 控制帧写出失败: {}", e.getMessage());
            }
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close(String reason) {
            if (!open) {
                return;
            }
            open = false;
            sendControl(WebSocketProtocol.closeFrame(reason));
        }
    }

    /**
     * WebSocket 连接封装，负责向对端发送帧。
     */
    private static final class WsConnection {
        /**
         * OUT
         */
        private final OutputStream out;

        /**
         * Ws Connection
         * @param out 输出流
         * @return 返回值
        */
        WsConnection(OutputStream out) {
            this.out = out;
        }

        /**
         * 发送文本消息。
         */
        void send(String text) {
            sendRaw(WebSocketProtocol.textFrame(text));
        }

        /**
         * 发送原始帧数据。
         */
        void sendRaw(byte[] frame) {
            try {
                synchronized (out) {
                    out.write(frame);
                    out.flush();
                }
            } catch (IOException e) {
                log.debug("[nio] IO 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * WebSocket 消息请求（与 JdkWebSocketServer.SimpleServerRequest 行为一致）。
     */
    private static final class WsServerRequest implements ServerRequest {
        /**
         * Topic
         */
        private final String topic;
        /**
         * 请求体
         */
        private final String body;
        /**
         * 请求体字节缓存（getBody/getContentLength 共用，避免每次编码一份新 byte[]）
         */
        private byte[] bodyBytes;
        /**
         * attributes（惰性创建：首次写入才分配，与 NIO/JDK 同口径）
         */
        private Map<String, Object> attributes;

        /**
         * Ws Server Request
         * @param body 字符串
         * @param topic 字符串
         * @return 返回值
        */
        WsServerRequest(String topic, String body) {
            this.topic = topic;
            this.body = body;
        }

        @Override public String getUri() { return "/ws/" + topic; }
        @Override public String getPath() { return "/ws/" + topic; }
        @Override public HttpMethod getMethod() { return HttpMethod.POST; }
        @Override public String getHeader(String name) { return null; }
        @Override public HttpHeader getHeaders() { return HttpHeader.create(); }
        @Override public Map<String, String> getParams() { return Collections.emptyMap(); }
        @Override public String getParam(String name) { return null; }
        @Override public String getContentType() { return "text/plain"; }
        @Override public long getContentLength() { return body != null ? bodyBytes().length : -1; }
        @Override public byte[] getBody() { return body != null ? bodyBytes() : new byte[0]; }
        private byte[] bodyBytes() {
            byte[] cached = bodyBytes;
            if (cached == null) {
                cached = body.getBytes(StandardCharsets.UTF_8);
                bodyBytes = cached;
            }
            return cached;
        }
        @Override public String getBodyString() { return body; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(getBody()); }
        @Override public String getRemoteAddress() { return "127.0.0.1"; }
        @Override public int getRemotePort() { return 0; }
        @Override public Map<String, Object> getAttributes() {
            Map<String, Object> attrs = attributes;
            if (attrs == null) {
                attrs = new ConcurrentHashMap<>();
                attributes = attrs;
            }
            return attrs;
        }
        @Override public Object getAttribute(String name) {
            Map<String, Object> attrs = attributes;
            return attrs == null ? null : attrs.get(name);
        }
        @Override public void setAttribute(String name, Object value) { getAttributes().put(name, value); }
    }

    /**
     * WebSocket 消息响应（与 JdkWebSocketServer.SimpleServerResponse 行为一致）。
     */
    private static final class WsServerResponse implements ServerResponse {
        /**
         * Connection
         */
        private final WsConnection connection;
        /**
         * 状态
         */
        private int status = 200;
        /**
         * Ended
         */
        private boolean ended;
        /**
         * Committed
         */
        private boolean committed;
        /**
         * 结果
         */
        private Object result;

        /**
         * Ws Server Response
         * @param connection 参数
         * @return 返回值
        */
        WsServerResponse(WsConnection connection) {
            this.connection = connection;
        }

        @Override public int getStatus() { return status; }
        @Override
        public ServerResponse setStatus(int statusCode) {
            this.status = statusCode;
            return this;
        }
        @Override
        public ServerResponse setBody(byte[] body) {
            this.result = body;
            return this;
        }
        @Override
        public ServerResponse setBody(String body) {
            this.result = body;
            return this;
        }
        @Override public ServerResponse setHeader(String name, String value) { return this; }
        @Override public String getHeader(String name) { return null; }
        @Override public HttpHeader getHeaders() { return HttpHeader.create(); }
        @Override public String getContentType() { return null; }
        @Override public ServerResponse setContentType(String contentType) { return this; }
        @Override public byte[] getBody() { return result instanceof byte[] b ? b : null; }
        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public ServerResponse sendRedirect(String location) { return this; }
        @Override public ServerResponse sendError(int code, String message) {
            this.status = code;
            this.result = message;
            this.ended = true;
            return this;
        }
        @Override public void flush() { }
        @Override public boolean isCommitted() { return committed; }
        @Override public boolean isEnded() { return ended; }
        @Override public void end() { this.ended = true; }
        @Override public ServerResponse reset() {
            if (!committed) {
                status = 200;
                result = null;
                ended = false;
            }
            return this;
        }
        @Override public void writeRaw(byte[] bytes) {
            connection.sendRaw(bytes);
        }
        @Override
        public ServerResponse setResult(Object result) {
            this.result = result;
            return this;
        }
        @Override public Object getResult() { return result; }
        @Override public ServerResponse sse() { return this; }
        @Override public void sseEvent(String event, String data) { }
        @Override public void sseClose() { }
    }

    /**
     * 判断是否保持连接
     * @param request 请求，不允许为 null
     * @param response 响应，不允许为 null
     * @return 是否成功（true 表示成功）
     */
    private boolean shouldKeepAlive(NioServerRequest request, NioServerResponse response) {
        if (response.isChannelClosed()) {
            return false;
        }
        // 优雅关闭排空期：存量 keep-alive 连接必须收到 Connection: close 并就此断开，
        // 否则客户端会一直复用这条连接，排空永远等不到 activeRequests==0（只能吃满
        // shutdownQuietPeriod 后被硬关，在途请求反而更容易被腰斩）。
        if (!accepting) {
            return false;
        }
        // 判定口径已收敛到 ServerRequest#isKeepAlivePreferred：NioServerRequest 在首次
        // 判定时扫描一次 Connection token 并缓存（AIO 共用同一请求类，同步受益），
        // 避免每请求重复做头查找与 token 扫描。
        return request.isKeepAlivePreferred();
    }

    /**
     * 安静关闭SocketChannel
     * @param ch 方法入参 ch
     */
    private static void closeQuietly(SocketChannel ch) {
        try {
            ch.close();
        } catch (IOException e) {
            log.debug("[nio] 关闭服务失败，已忽略: {}", e.getMessage());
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
            } catch (IOException e) {
                log.debug("[nio] IO 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 在分片 0 的事件循环线程内注册 OP_ACCEPT。
     *
     * <p>必须与 {@code select()} 同线程调用：跨线程 {@code register} 与 {@code select()}
     * 并发时，JDK 不保证 select 能看到新注册的键，表现为「连接建立成功但永不 accept」。
     * 因此调用方只能发布 {@link #pendingAcceptChannel}，真正的注册动作统一收敛到这里。</p>
     *
     * @param sel 分片 0 的选择器
     */
    private void registerAcceptChannel(Selector sel) {
        ServerSocketChannel channel = pendingAcceptChannel;
        if (channel == null) {
            channel = serverChannel;
        }
        pendingAcceptChannel = null;
        // 不检查 running:start() 模板在 doStart 返回后才置位，此时（事件循环刚启动）
        // running 仍为 false，检查会让首个 OP_ACCEPT 永不注册，服务器不接受任何连接
        if (channel == null || !channel.isOpen()) {
            return;
        }
        try {
            channel.register(sel, SelectionKey.OP_ACCEPT);
        } catch (Exception e) {
            log.warn("nio 注册 OP_ACCEPT 失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 恢复接纳。
     *
     * <p>{@link #doStopAccepting()} 关闭了监听通道（摘流），要恢复必须重新 bind 同一端口。
     * 重新 bind 出的通道不能在本线程直接 register（与事件循环的 select 跨线程竞态），
     * 只发布到 {@link #pendingAcceptChannel} 并唤醒分片 0，由事件循环线程完成注册。</p>
     */
    @Override
    protected void doStartAccepting() {
        if (serverChannel != null && serverChannel.isOpen()) {
            return;
        }
        Selector[] sels = selectors;
        if (sels == null || sels.length == 0 || sels[0] == null) {
            return;
        }
        try {
            ServerSocketChannel channel = ServerSocketChannel.open();
            channel.configureBlocking(false);
            channel.setOption(StandardSocketOptions.SO_REUSEADDR, setting.isSoReuseAddr());
            // 与首次 bind 同口径：内核接收窗口跟随 maxReadBufferSize（注释见启动 bind 处）
            channel.setOption(StandardSocketOptions.SO_RCVBUF, Math.max(setting.getMaxReadBufferSize(), Math.max(setting.getBufferSize(), 16384)));
            channel.bind(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(HANDSHAKE_BACKLOG));
            this.serverChannel = channel;
            this.pendingAcceptChannel = channel;
            sels[0].wakeup();
            log.info("NIO HttpServer 已恢复接纳：{}:{}", setting.getHost(), setting.getPort());
        } catch (IOException e) {
            log.warn("NIO HttpServer 恢复接纳失败: {}", e.getMessage(), e);
        }
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        if (selectors != null) {
            for (Selector sel : selectors) {
                try {
                    sel.close();
                } catch (IOException e) {
                    log.debug("[nio] 关闭连接失败，已忽略: {}", e.getMessage());
                }
            }
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        if (acceptorPool != null) {
            acceptorPool.shutdownNow();
        }
        if (serverChannel != null) {
            try {
                serverChannel.close();
            } catch (IOException e) {
                log.debug("[nio] IO 操作失败，已忽略: {}", e.getMessage());
            }
        }
        wsConnections.clear();
        log.info("NIO HttpServer stopped");
    }

    /**
     * 远端地址未知(安全标识),不在魔法值白名单内使用字面量。
     */
    private static final String UNKNOWN_REMOTE = "address unknown";

    /**
     * 安全地获取通道的远端地址(关闭或取不到时返回 unknown)。
     *
     * @param channel 套接字通道,可为 null
     * @return 远端地址字符串
     */
    private static String safeRemote(java.nio.channels.SocketChannel channel) {
        if (channel == null) {
            return UNKNOWN_REMOTE;
        }
        try {
            return String.valueOf(channel.getRemoteAddress());
        } catch (Exception e) {
            return UNKNOWN_REMOTE;
        }
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }
}
