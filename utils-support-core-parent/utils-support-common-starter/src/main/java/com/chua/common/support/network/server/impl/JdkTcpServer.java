package com.chua.common.support.network.server.impl;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.lang.algorithm.crypto.StreamCodec;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.tcp.TcpServer;
import com.chua.common.support.network.tcp.callback.TcpServerHandler;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.ArrayUtils;

/**
 * 基于 JDK NIO 多 Selector Reactor 的 TCP 服务器实现。
 *
 * <p>采用「一个接收线程 + 多个 IO Selector 线程 + Worker 线程池」的 Reactor 模式：</p>
 * <ul>
 *   <li>接收线程只处理 {@code OP_ACCEPT}，接受连接后轮询注册到某个 IO Selector，分散读压力</li>
 *   <li>IO 线程只分发读事件与拼帧，业务处理交由 Worker 线程池，避免业务慢操作阻塞 IO 事件循环</li>
 * </ul>
 *
 * <p>同时实现 {@link TcpServer} 长度帧协议（4 字节大端长度头 + 消息体），
 * 兼容既有流式 {@link TcpHandler} / {@link TcpMethod} / 默认回显处理。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * // 帧式协议（实现 TcpServer，RPC 等场景）
 * JdkTcpServer server = new JdkTcpServer(ServerSetting.defaults())
 *         .setHandler(bytes -> bytes);   // 帧处理
 * server.start();
 *
 * // 流式协议（兼容既有 TcpHandler / TcpMethod / 回显）
 * JdkTcpServer server = new JdkTcpServer(setting)
 *         .registerHandler("*", (in, out) -> {
 *             byte[] buffer = new byte[1024];
 *             int read = in.read(buffer);
 *             if (read > 0) {
 *                 out.write(("echo:" + new String(buffer, 0, read)).getBytes());
 *                 out.flush();
 *             }
 *         });
 * }</pre>
 *
 * @author CH
 * @since 2026/07/26
 */
@Slf4j
@Spi({"jdk-tcp", "tcp"})
public class JdkTcpServer extends AbstractServer implements TcpServer {

    /**
     * 长度头字节数
     */
    private static final int HEADER_SIZE = 4;

    /**
     * 消息体长度上限（字节），默认 8MB
     */
    private static final int MAX_BODY_SIZE = 8 * 1024 * 1024;

    /**
     * 回显缓冲（ThreadLocal 复用，避免每连接分配 8KB）
     */
    private static final ThreadLocal<byte[]> THREAD_LOCAL_BUFFER =
            ThreadLocal.withInitial(() -> new byte[8192]);

    /**
     * 服务器通道
     */
    private ServerSocketChannel serverChannel;

    /**
     * 接收连接用 Selector（专用线程）
     */
    private Selector acceptSelector;

    /**
     * 监听通道的注册键（用于摘流/恢复接纳，不需关闭通道）。
     */
    private volatile SelectionKey acceptKey;

    /**
     * IO Selector 数组（多线程分发读事件）
     */
    private Selector[] ioSelectors;

    /**
     * IO Selector 线程数组
     */
    private Thread[] ioThreads;

    /**
     * 下一个 IO Selector 分配游标（轮询注册新连接）
     */
    private final AtomicInteger ioCursor = new AtomicInteger();

    /**
     * IO Selector 线程数
     */
    private int ioThreadsCount = 0;

    /**
     * 接收连接专用线程
     */
    private Thread acceptThread;

    /**
     * 流式处理虚拟线程池（流式协议模式）
     */
    private ExecutorService virtualPool;

    /**
     * 帧式处理器（{@link TcpServer} 接口）
     */
    private volatile TcpServerHandler frameHandler;

    /**
     * 传输加密实现（doStart 时按 encryptType 解析并缓存；null 表示未启用加密，连接路径零开销）
     */
    private volatile StreamCodec streamCodec;

    /**
     * 流式处理器表（兼容既有 API）
     */
    private final Map<String, TcpHandler> handlers = new ConcurrentHashMap<>();

    /**
     * 原始 Socket 处理器表：在流式包装前拿到底层 Socket（含 SocketChannel），
     * 供需要自行接管非阻塞 NIO 的协议服务器使用（如 FRP 单共享 Selector 管道）。
     */
    private final Map<String, RawSocketHandler> socketHandlers = new ConcurrentHashMap<>();

    /**
     * 粘包处理配置：是否启用固定长度帧解析
     */
    private boolean fixedLengthEnabled = false;

    /**
     * 固定长度帧大小（字节）
     */
    private int fixedLength = 0;

    /**
     * 长度字段偏移量（从 0 开始）
     */
    private int lengthFieldOffset = 0;

    /**
     * 长度字段占用字节数（1, 2, 4, 8）
     */
    private int lengthFieldLength = 4;

    /**
     * 长度调整值（帧长度 = 读取的长度 + 此值）
     */
    private int lengthAdjustment = 0;

    /**
     * 初始跳过字节数
     */
    private int lengthIncludesHeaderCount = 1;

    /**
     * 创建 JdkTcpServer 实例
     * @param setting setting
     */
    public JdkTcpServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * 设置 IO Selector 线程数。
     *
     * @param ioThreads IO Selector 线程数，小于等于 0 时使用默认 CPU 核数
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer setIoThreads(int ioThreads) {
        this.ioThreadsCount = ioThreads;
        return this;
    }

    /**
     * 设置固定长度帧解析。
     *
     * @param length 每条消息的固定字节数
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer setPacketLength(int length) {
        this.fixedLengthEnabled = true;
        this.fixedLength = length;
        return this;
    }

    /**
     * 设置长度字段偏移量。
     *
     * @param offset 长度字段在帧中的起始位置（从 0 开始）
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer setLengthFieldOffset(int offset) {
        this.lengthFieldOffset = offset;
        return this;
    }

    /**
     * 设置长度字段占用字节数。
     *
     * @param length 长度字段字节数（1, 2, 4, 8）
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer setLengthFieldLength(int length) {
        this.lengthFieldLength = length;
        return this;
    }

    /**
     * 设置长度调整值。
     *
     * @param adjustment 帧长度 = 读取的长度 + 此值
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer setLengthAdjustment(int adjustment) {
        this.lengthAdjustment = adjustment;
        return this;
    }

    /**
     * 设置初始跳过字节数。
     *
     * @param count 初始跳过的字节数
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer setLengthIncludesHeaderCount(int count) {
        this.lengthIncludesHeaderCount = count;
        return this;
    }

    /**
     * 设置Handler
     */
    @Override
    public JdkTcpServer setHandler(TcpServerHandler handler) {
        this.frameHandler = handler;
        return this;
    }

    /**
     * Do开始
     */
    @Override
    protected void doStart() {
        try {
            InetSocketAddress addr = new InetSocketAddress(setting.getHost(), setting.getPort());
            serverChannel = ServerSocketChannel.open();
            serverChannel.configureBlocking(false);
            serverChannel.setOption(java.net.StandardSocketOptions.SO_REUSEADDR, setting.isSoReuseAddr());
            serverChannel.bind(addr, setting.resolveBacklog(2048));
            // 回填实际端口（port=0 时由系统分配）
            setting.setPort(serverChannel.socket().getLocalPort());

            // 传输加密：启动时解析 SPI 一次并缓存，避免每连接重复初始化
            if (setting.isEncrypt()) {
                String encryptKey = setting.getEncryptKey();
                if (StringUtils.isBlank(encryptKey)) {
                    log.warn("TCP 加密已启用但未配置 encryptKey，连接将按明文处理");
                } else {
                    try {
                        streamCodec = StreamCodec.buildStream(setting.getEncryptType(), encryptKey);
                        log.debug("TCP 传输加密: {}", setting.getEncryptType());
                    } catch (IllegalArgumentException e) {
                        throw new IllegalStateException("TCP 传输加密初始化失败: " + e.getMessage(), e);
                    }
                }
            }

            acceptSelector = Selector.open();
            acceptKey = serverChannel.register(acceptSelector, SelectionKey.OP_ACCEPT);

            // 必须先置运行标志再启动线程，否则 IO/接收线程读到 false 立即退出
            running = true;

            // IO Selector 线程数：优先显式 setIoThreads，其次按 CPU 核数扩展(至少4,充分并行读/拼帧)
            int ioCount = ioThreadsCount > 0 ? ioThreadsCount : setting.getIoThreads();
            if (ioCount <= 0) {
                ioCount = Math.max(4, Runtime.getRuntime().availableProcessors());
            }
            ioThreadsCount = ioCount;

            ioSelectors = new Selector[ioThreadsCount];
            ioThreads = new Thread[ioThreadsCount];
            for (int i = 0; i < ioThreadsCount; i++) {
                final Selector ioSelector = Selector.open();
                ioSelectors[i] = ioSelector;
                final int idx = i;
// 守护/后台线程：有独立生命周期，不适合交给通用执行器
                ioThreads[i] = new Thread(() -> ioEventLoop(ioSelector), "jdk-tcp-io-" + idx);
                ioThreads[i].setDaemon(true);
                ioThreads[i].start();
            }

            // 虚拟线程池处理连接/请求业务（高并发，JDK21+）
            virtualPool = Executors.newVirtualThreadPerTaskExecutor();

// 守护/后台线程：有独立生命周期，不适合交给通用执行器
            acceptThread = new Thread(this::acceptLoop, "jdk-tcp-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            log.info("JDK TcpServer started on {}:{} (ioThreads={}, workers={}, nio=true)",
                    setting.getHost(), setting.getPort(), ioThreadsCount, setting.getWorkerThreads());
        } catch (IOException e) {
            throw new RuntimeException("TCP 服务器启动失败", e);
        }
    }

    /**
     * 停止接纳：把监听通道从 accept Selector 上摘下来。
     *
     * <p>不关闭通道（那样端口就放了，恢复要重新 bind）：只取消 {@code OP_ACCEPT} 关注，
     * 攒在 accept 循环里的事件自然不再触发；内核里已完成握手的队列留给后面的
     * {@link #doStartAccepting()} 一并接纳，或者连接方超时。存量连接由 IO Selector 继续服务。</p>
     *
     * <p>用醒 Selector 的方式让 {@code acceptLoop} 立刻离开 {@code select} 阻塞，
     * 否则最长要等一个 select 超时周期才会生效。</p>
     */
    @Override
    protected void doStopAccepting() {
        SelectionKey key = this.acceptKey;
        if (key != null && key.isValid()) {
            key.interestOps(0);
        }
        Selector selector = this.acceptSelector;
        if (selector != null) {
            try {
                selector.wakeup();
            } catch (Exception e) {
                log.debug("唤醒 accept Selector 失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 恢复接纳：重新关注 {@code OP_ACCEPT}。
     *
     * <p>通道一直保持打开，所以恢复只需改关注位，不用重新 bind（也就没有端口被别人
     * 抢占的风险）。</p>
     */
    @Override
    protected void doStartAccepting() {
        SelectionKey key = this.acceptKey;
        if (key != null && key.isValid()) {
            key.interestOps(SelectionKey.OP_ACCEPT);
        }
        Selector selector = this.acceptSelector;
        if (selector != null) {
            try {
                selector.wakeup();
            } catch (Exception e) {
                log.debug("唤醒 accept Selector 失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        running = false;
        try {
            if (acceptSelector != null) {
                acceptSelector.wakeup();
                acceptSelector.close();
            }
        } catch (IOException ignored) {
            // NOTHING
        }
        if (ioSelectors != null) {
            for (Selector ioSelector : ioSelectors) {
                try {
                    if (ioSelector != null) {
                        ioSelector.wakeup();
                        ioSelector.close();
                    }
                } catch (IOException ignored) {
                    // NOTHING
                }
            }
        }
        try {
            if (serverChannel != null) {
                serverChannel.close();
            }
        } catch (IOException e) {
            log.debug("关闭 TCP 服务端通道失败，已忽略: {}", e.getMessage());
        }
        ThreadUtils.closeQuietly(virtualPool);
        log.info("JDK TcpServer stopped");
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.TCP;
    }

    /**
     * 接收连接专用线程：accept 后根据处理模式分发。
     * <p>帧式协议（注册了 {@link TcpServerHandler}）走 NIO Reactor 拼帧；
     * 流式协议（{@link TcpHandler} / 默认回显）走虚拟线程阻塞处理。</p>
     */
    private void acceptLoop() {
        while (running) {
            try {
                acceptSelector.select(1000);
                Set<SelectionKey> keys = acceptSelector.selectedKeys();
                Iterator<SelectionKey> it = keys.iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();
                    try {
                        if (!key.isValid()) {
                            continue;
                        }
                        if (key.isAcceptable()) {
                            doAccept(key);
                        }
                    } catch (Throwable t) {
                        // 单条连接的异常（典型是连接被并发关闭后 isAcceptable()
                        // 抛 CancelledKeyException）不允许杀死接收线程：
                        // 接收线程一死，服务就再也不接受任何新连接。
                        log.warn("Accept 分发异常: {} -> {}",
                                t.getClass().getSimpleName(), t.getMessage());
                    }
                }
            } catch (ClosedSelectorException e) {
                break;
            } catch (Throwable t) {
                if (running) {
                    log.error("接受连接异常", t);
                }
            }
        }
    }

    /**
     * IO Selector 线程：只负责读事件分发与拼帧，业务处理交给 Worker 线程池。
     *
     * @param ioSelector 该线程专属的 Selector
     */
    private void ioEventLoop(Selector ioSelector) {
        while (running) {
            try {
                ioSelector.select(1000);
                Set<SelectionKey> keys = ioSelector.selectedKeys();
                Iterator<SelectionKey> it = keys.iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();
                    try {
                        if (!key.isValid()) {
                            continue;
                        }
                        if (key.isWritable()) {
                            // 续写未写完的响应帧：写就绪才回写，不再忙等 Thread.yield()
                            flushPendingWrite(key);
                        }
                        if (key.isReadable()) {
                            doRead(key);
                        }
                    } catch (Throwable t) {
                        // 单条连接的异常（典型是连接已被 worker 并发关闭后
                        // isReadable()/isWritable() 抛 CancelledKeyException）
                        // 只清理该连接，绝不允许杀死 IO 事件循环线程：
                        // 线程一死，这个 Selector 上所有连接的读写全部停摆。
                        log.warn("IO 分发异常: {} -> {}",
                                t.getClass().getSimpleName(), t.getMessage());
                        closeConnection(key, null,
                                key.attachment() instanceof Attachment a ? a : null);
                    }
                }
            } catch (ClosedSelectorException e) {
                break;
            } catch (Throwable t) {
                if (running) {
                    log.error("IO selector error", t);
                }
            }
        }
    }

    /**
     * 续写未完成的响应帧。
     *
     * <p>非阻塞通道上「写不完」是常态（对端背压、内核发送缓冲满），旧实现在
     * {@code while (buf.hasRemaining()) { write; if (0) Thread.yield(); }} 里死循环，
     * 吃满一个 CPU 核却毫无进展，几十个慢客户端就足以拖垮整台机器。
     * 正确做法是把剩余字节挂到连接上，注册 OP_WRITE，等内核告诉我们可写再续。</p>
     *
     * @param key 选择键
     */
    private void flushPendingWrite(SelectionKey key) {
        Attachment att = (Attachment) key.attachment();
        if (att == null) {
            return;
        }
        // 写出部分不需要锁：门控不变式保证「pendingWrite 非空期间不存在在途 worker」——
        // 挂回 OP_READ 的判定要求 pendingWrite==null，派发下一帧又必须先挂回 OP_READ，
        // 所以 flush 还在排空前，下一个 writeFrame 不可能出现，本方法独占这块缓冲。
        // （原缺陷 3 的交接锁守的就是这个窗口，门控建立后它已不可达。）
        ByteBuffer buffer = att.pendingWrite;
        if (buffer == null) {
            clearWriteInterest(key);
            return;
        }
        try {
            SocketChannel channel = (SocketChannel) key.channel();
            channel.write(buffer);
            if (buffer.hasRemaining()) {
                return;
            }
            // 排空完成：置空 + 摘写兴趣 + 挂回读兴趣，整段持锁，
            // 与 worker finally 的挂回决策互斥（见那里的说明）。
            // worker 还在途（workerInFlight=true）时这里跳过挂回，
            // 由 worker 的 finally 判定后挂回；反之由这里挂回，二者恰居其一。
            synchronized (key) {
                att.pendingWrite = null;
                clearWriteInterest(key);
                if (!att.workerInFlight && key.isValid()) {
                    att.readCleared = false;
                    addReadInterest(key);
                    att.ioSelector.wakeup();
                }
            }
        } catch (IOException e) {
            log.debug("续写响应失败，关闭连接: {}", e.getMessage());
            att.pendingWrite = null;
            closeChannel(key);
        }
    }

    /**
     * DoAccept
     * @param key 键，不允许为 null
     * @return 返回值
     * @throws IOException 异常
    */
    private void doAccept(SelectionKey key) throws IOException {
        SocketChannel sc;
        int accepted = 0;
        int batch = Math.max(setting.getAcceptBatch(), 1);
        // 批量 drain：突发建连时一次就绪可能有成百上千条已完成握手的连接排队，
        // 一次只 accept 一个会让队尾排到客户端超时
        while (accepted++ < batch && (sc = ((ServerSocketChannel) key.channel()).accept()) != null) {
            if (!accepting) {
                // 优雅关闭中：不再接纳，直接关闭（存量连接不受影响）
                try {
                    sc.close();
                } catch (IOException ignored) {
                    // 关闭失败不影响接纳后续连接
                }
                continue;
            }
            if (!tryAcquireConnection()) {
                // 超限：直接关闭（非 HTTP 协议回 503 无意义），并让监控可见
                try {
                    sc.close();
                } catch (IOException ignored) {
                    // 关闭失败不影响接纳后续连接
                }
                continue;
            }
            if (frameHandler != null && streamCodec == null) {
                // 帧式协议（明文）：注册到 IO Selector，NIO 拼帧
                sc.configureBlocking(false);
                sc.setOption(StandardSocketOptions.TCP_NODELAY, setting.isTcpNoDelay());
                applyChannelSocketOptions(sc);
                Selector ioSelector = ioSelectors[Math.floorMod(ioCursor.getAndIncrement(), ioSelectors.length)];
                sc.register(ioSelector, SelectionKey.OP_READ, new Attachment(ioSelector));
            } else {
                // 流式协议，以及「帧式 + 传输加密」：加密只能走流 API，统一由虚拟线程阻塞处理
                Socket socket = sc.socket();
                socket.setTcpNoDelay(setting.isTcpNoDelay());
                applySocketOptions(socket);
                try {
                    virtualPool.submit(() -> handleConnection(socket));
                } catch (Exception e) {
                    log.warn("TCP 任务被拒绝: {}", e.getMessage(), e);
                    releaseConnection();
                    try {
                        socket.close();
                    } catch (IOException ioe) {
                        log.debug("拒绝任务后关闭 socket 失败，已忽略: {}", ioe.getMessage());
                    }
                }
            }
        }
    }

    /**
     * Do读取
     * @param key 键，不允许为 null
     * @return 返回值
     * @throws IOException 异常
    */
    private void doRead(SelectionKey key) throws IOException {
        SocketChannel sc = (SocketChannel) key.channel();
        Attachment att = (Attachment) key.attachment();
        synchronized (key) {
            if (att.workerInFlight) {
                // worker 在途期间到达的新数据（流水线/批量请求）：先摘读兴趣，
                // 等 worker 完成后再挂回；否则 level-triggered Selector 会因内核
                // 仍有未读数据而反复唤醒事件循环，形成忙转。
                //
                // 摘兴趣与置 readCleared 必须和 worker finally 的挂回判定同锁：
                // 分开做会交错成「事件循环刚清掉兴趣、worker 已判定无需挂回」，
                // 读兴趣永久丢失，连接停摆（实测批量压测 1.2 万帧后卡死）。
                if (!att.readCleared) {
                    att.readCleared = true;
                    clearReadInterest(key);
                }
                return;
            }
        }
        if (readFrame(sc, att)) {
            dispatchFrame(key, sc, att);
        }
    }

    /**
     * 从连接读缓冲里取出一帧并派发 worker。
     *
     * <p>调用前提：{@link #readFrame} 已确认缓冲中有一帧完整数据
     * （{@code att.bodyLen} 有效）。帧体复制成独立数组后交给 worker，
     * 读缓冲只保留后续未消费的字节。</p>
     *
     * @param key 选择键
     * @param sc  通道
     * @param att 连接级拼帧上下文
     */
    private void dispatchFrame(SelectionKey key, SocketChannel sc, Attachment att) {
        // 帧体在 readBuf 里的位置由 bodyLen 决定；复制出去后 worker 不再持有读缓冲，
        // 事件循环可以继续 read 追加而不会破坏在途请求的数据。
        byte[] body = att.takeBody();
        // 单连接严格串行：同一连接同时只允许一个 worker。
        //
        // 派发前不再无条件摘读兴趣：请求-响应式协议在 worker 处理期间通常
        // 没有新数据，保留读兴趣能让下一条请求直接唤醒 Selector，省掉
        // worker 完成后的 wakeup 与兴趣位往返；若确有数据在途，本轮
        // doRead 的 workerInFlight 分支会摘兴趣并在完成后挂回，语义不变。
        att.workerInFlight = true;
        virtualPool.execute(() -> {
            try {
                processRequest(sc, body, att);
            } finally {
                finishWorker(key, att);
            }
        });
    }

    /**
     * worker 完成后的收尾：清在途标记，并按「剩余响应 / 缓冲中已攒下的后续帧 /
     * 读兴趣是否需要挂回」三个条件决定下一步。
     *
     * <p>必须放在 finally：handler 抛异常时若忘了挂回读兴趣，这条连接就会
     * 永久停摆（客户端还在发，服务端再也不读）。</p>
     *
     * <p>但只有在本帧响应已写尽时才放行下一帧：{@code pendingWrite} 是单槽，
     * 若它还有剩余字节就放行，下一个 worker 的 writeFrame 会把这块缓冲覆盖掉，
     * 前一条响应的后半截永久丢失。门控判定必须整段持锁：flush 排空完成后的
     * 挂回决策在另一线程，两边各自判一次会交错成双跳过（谁都不挂回 → 连接停摆）
     * 或双放行（worker 判完后 flush 才挂回并派发，worker 的陈旧挂回让下一帧
     * 与在途 worker 并发）。锁内两方顺序执行时后到方必然看到先到方的完整结果，
     * 二选一恰好挂回一次。</p>
     *
     * @param key 选择键
     * @param att 连接级拼帧上下文
     */
    private void finishWorker(SelectionKey key, Attachment att) {
        synchronized (key) {
            att.workerInFlight = false;
            if (!key.isValid()) {
                // 连接已并发关闭，不再碰兴趣位
                return;
            }
            if (att.pendingWrite != null) {
                // 响应还有剩余字节未写出：pendingWrite 是单槽，
                // 在排空之前绝不能再读下一帧，否则新响应会覆盖它。
                if (!att.readCleared) {
                    att.readCleared = true;
                    clearReadInterest(key);
                }
                return;
            }
            if (att.hasBufferedFrame()) {
                // 同一次读事件里已经攒下后续完整帧（流水线/批量发送）：
                // 直接派发下一帧，省掉「挂回 OP_READ → Selector 唤醒 → read」
                // 一整轮往返（实测每帧省 1 次 read 系统调用与一次唤醒）。
                dispatchFrame(key, (SocketChannel) key.channel(), att);
                return;
            }
            if (att.readCleared) {
                att.readCleared = false;
                addReadInterest(key);
                att.ioSelector.wakeup();
            }
        }
    }

    /**
     * 从连接读缓冲里解析一帧：不足一帧时继续 read 补数据，凑满即返回。
     *
     * <p>旧实现用 4 字节 {@code headerBuf} 单独读长度头、再为 body 分配新缓冲
     * 读体，每帧至少两次 read 系统调用。现在改为「一个连接级读缓冲 + 一次 read
     * 尽量多拿」，常见的一请求一响应（1 KiB 帧）只需一次系统调用；同一读事件
     * 里到达的多帧留在缓冲中，由 {@link #finishWorker} 连续派发。</p>
     *
     * @param sc  通道
     * @param att 连接级拼帧上下文
     * @return 是否已凑满一帧（true 表示可派发）
     * @throws IOException 读失败或帧长度非法
     */
    private boolean readFrame(SocketChannel sc, Attachment att) throws IOException {
        ByteBuffer buf = att.readBuf;
        if (buf == null) {
            // 懒分配：空闲连接（从未收到数据）不占用读缓冲
            buf = att.readBuf = ByteBuffer.allocate(Math.max(setting.getBufferSize(), 8192));
        }
        while (true) {
            // 不变式：写模式下有效数据为 [0, position)，下一帧从 0 开始
            if (buf.position() >= HEADER_SIZE) {
                int bodyLen = buf.getInt(0);
                if (bodyLen <= 0 || bodyLen > MAX_BODY_SIZE) {
                    closeChannel(keyFor(sc, att));
                    throw new IOException("Invalid body length: " + bodyLen);
                }
                int total = HEADER_SIZE + bodyLen;
                if (buf.position() >= total) {
                    att.bodyLen = bodyLen;
                    return true;
                }
                if (total > buf.capacity()) {
                    // 大帧：按需扩容。有效数据仍是从 0 开始的写模式区间
                    buf = growReadBuffer(buf, total);
                    att.readBuf = buf;
                }
            }
            // 未凑满一帧：直接续读（写模式 position 即写入游标，无需 compact）
            int r = sc.read(buf);
            if (r < 0) {
                closeChannel(keyFor(sc, att));
                return false;
            }
            if (r == 0) {
                return false;
            }
        }
    }

    /**
     * 把读缓冲扩容到至少 {@code required} 字节（几何级数，避免逐字节重配）。
     *
     * @param old      当前缓冲（写模式，有效数据为 {@code [0, position)}）
     * @param required 所需最小容量
     * @return 扩容后的缓冲（写模式，position 与旧缓冲一致）
     */
    private static ByteBuffer growReadBuffer(ByteBuffer old, int required) {
        int capacity = old.capacity();
        int newCapacity = Math.max(capacity, 1);
        while (newCapacity < required) {
            int doubled = newCapacity << 1;
            if (doubled <= 0) {
                newCapacity = required;
                break;
            }
            newCapacity = doubled;
        }
        ByteBuffer grown = ByteBuffer.allocate(newCapacity);
        grown.put(old.array(), 0, old.position());
        return grown;
    }

    /**
     * KeyFor
     * @param sc 方法入参 sc
     * @param att 方法入参 att
     * @return Selection键 对象
     */
    private SelectionKey keyFor(SocketChannel sc, Attachment att) {
        return sc.keyFor(att.ioSelector);
    }

    /**
     * 处理Request
     * @param sc 方法入参 sc
     * @param reqData 请求数据，不允许为 null
     * @param att 方法入参 att
     */
    private void processRequest(SocketChannel sc, byte[] reqData, Attachment att) {
        // frameHandler 是 volatile：必须先取进局部变量再判空使用。
        // 原写法「if (frameHandler == null || ...) { frameHandler.handle(...) }」有两个问题：
        // 一是判空命中后立刻解引用，等于自己造了一条必然 NPE 的路径；
        // 二是判空与解引用之间可能被并发置空（TOCTOU），即使条件项写对也一样会炸。
        TcpServerHandler handler = this.frameHandler;
        if (handler == null) {
            // 正常流程走不到：doAccept 只在 frameHandler 非空时才进入帧式路径。落到这里只可能是
            // 运行时 setHandler(null)，明确关连接，而不是抛 NPE 后留下误导性的错误日志。
            closeConnection(keyFor(sc, att), sc, att);
            return;
        }
        if (urlMappingFilter == null || urlMappingFilter.getFactory().routeCount() == 0) {
            // 无 URL 路由时走旧帧式路径（零开销）
            try {
                byte[] respData = handler.handle(reqData);
                if (respData != null) {
                    writeResponse(sc, att, respData);
                }
            } catch (Exception e) {
                log.error("Process request error", e);
                closeChannel(keyFor(sc, att));
            }
            return;
        }
        // URL 路由模式：将帧体解析为 HTTP 请求，走完整 Filter Chain
        InetSocketAddress remoteAddr = null;
        try {
            java.net.Socket socket = sc.socket();
            remoteAddr = (InetSocketAddress) socket.getRemoteSocketAddress();
        } catch (Exception ignored) {
            // NOTHING
        }
        TcpServerRequest request = new TcpServerRequest(reqData, remoteAddr, setting.getCharset(), setting.getMaxRequestSize());
        TcpServerResponse response = new TcpServerResponse();
        try {
            handleRequest(request, response);
        } catch (Exception e) {
            log.error("Process request error", e);
            closeChannel(keyFor(sc, att));
            return;
        }
        if (!response.isEnded()) {
            response.end();
        }
        byte[] respFrame = response.getReadyBytes();
        if (ArrayUtils.isNotEmpty(respFrame)) {
            writeResponse(sc, att, respFrame);
        } else {
            writeEmptyResponse(sc, att);
        }
    }

    /**
     * 写回空响应（200 + Content-Length: 0）。
     * @param sc  方法入参 sc
     * @param att 方法入参 att
     */
    private void writeEmptyResponse(SocketChannel sc, Attachment att) {
        writeFrame(sc, att, TcpFrameWriter.EMPTY_RESPONSE_BYTES);
    }

    /**
     * 将响应帧写入通道：先尝试一次同步写，未写完的剩余字节挂到连接上，
     * 注册 OP_WRITE 由 {@link #flushPendingWrite(SelectionKey)} 续写。
     *
     * <p>旧实现是在非阻塞通道上 {@code while (hasRemaining()) { write; Thread.yield() }}
     * 忙等：对端一旦不读，就会有一个线程在自旋里烧满 CPU，且永不超时。
     * 非阻塞通道的「写不完」是正常状态，必须交还给 Selector。</p>
     *
     * @param sc       目标通道
     * @param att      连接级拼帧上下文，直接复用不再反查
     * @param respData 响应帧字节（不含长度头）
     */
    private void writeResponse(SocketChannel sc, Attachment att, byte[] respData) {
        if (respData.length > MAX_BODY_SIZE) {
            log.warn("Response too large: {}", respData.length);
            return;
        }
        writeFrame(sc, att, respData);
    }

    /**
     * 以「4 字节长度头 + 消息体」的帧格式写出。
     *
     * @param sc   目标通道
     * @param att  连接级拼帧上下文
     * @param data 消息体
     */
    private void writeFrame(SocketChannel sc, Attachment att, byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(HEADER_SIZE + data.length);
        buf.putInt(data.length);
        buf.put(data);
        buf.flip();
        // key 必须在 try 外取：异常分支也要能拿到它去归还连接预算
        SelectionKey k = att == null ? null : sc.keyFor(att.ioSelector);
        try {
            int written = sc.write(buf);
            if (!buf.hasRemaining() || written < 0) {
                return;
            }
            // 未写完：剩余字节挂到连接上，注册 OP_WRITE 由事件循环续写。
            // att 由读事件直接传入，省去 resolveAttachment() 遍历所有 Selector 做 keyFor 反查。
            if (att == null) {
                log.debug("连接无拼帧上下文，未写完的响应被丢弃（对端可能已退出）");
                return;
            }
            if (k == null || !k.isValid()) {
                log.debug("连接已注销，丢弃剩余响应字节");
                return;
            }
            // 挂缓冲与登记写兴趣无需与 flush 同锁：flush 只可能在「挂回读兴趣 → 派发
            // 下一个 worker」之后才碰新缓冲，而挂回读兴趣的前提正是 pendingWrite==null，
            // 即本方法的赋值早已完成。交接窗口已由该门控关闭（原缺陷 3 的锁）。
            att.pendingWrite = buf;
            addWriteInterest(k);
            att.ioSelector.wakeup();
        } catch (Exception e) {
            log.error("Write response error", e);
            // 写失败必须走 closeConnection：它是帧式协议归还连接预算的唯一出口。
            // 原先这里只 sc.close()，预算不回收，长时间运行后活跃计数只增不减，
            // 最终 tryAcquireConnection() 会把正常的新连接全部拒掉。
            if (att != null) {
                att.pendingWrite = null;
            }
            closeConnection(k, sc, att);
        }
    }

    /**
     * 关闭Channel
     *
     * <p>帧式协议的连接关闭统一收敛到这里，因此连接预算也在这里归还：
     * 一条连接可能因「解析错误 / 对端关闭 / 写失败 / stop()」多条路径关闭，
     * 归还必须幂等，故以 {@link Attachment#budgetReleased} 的 CAS 做一次性标记。</p>
     *
     * @param key 键，不允许为 null
     */
    private void closeChannel(SelectionKey key) {
        if (key == null) {
            return;
        }
        Attachment att = key.attachment() instanceof Attachment a ? a : null;
        closeConnection(key, null, att);
    }

    /**
     * 关闭连接并归还预算：key 已失效（尚未注册或已注销）时退化为直接关通道，
     * 但预算仍按 {@code att} 幂等归还。
     *
     * <p>存在这个重载是因为 {@link #writeFrame} 的异常路径可能拿不到有效 key，
     * 而那条路径同样必须归还预算，否则活跃连接计数只减不加、迟早把新连接全部拒掉。</p>
     *
     * @param key     选择键，可为 null
     * @param channel 通道，key 为 null 时用它兜底，可为 null
     * @param att     连接级上下文，可为 null
     */
    private void closeConnection(SelectionKey key, SocketChannel channel, Attachment att) {
        try {
            if (key != null) {
                key.channel().close();
                key.cancel();
            } else if (channel != null) {
                channel.close();
            }
        } catch (IOException ignored) {
            // 关闭失败不影响预算归还
        }
        if (att != null && att.budgetReleased.compareAndSet(false, true)) {
            releaseConnection();
        }
    }

    /**
     * 注册写兴趣（worker 线程在挂起 {@code pendingWrite} 后调用）。
     *
     * <p>{@code SelectionKey.interestOps(int)} 自身是同步的，但「读当前位 → 改 → 写回」
     * 这个复合动作不是原子的。worker 置 {@code OP_WRITE} 与事件循环清 {@code OP_WRITE}
     * 并发交错时，后写的一方会用自己的快照覆盖前一方，写兴趣就此丢失，
     * 于是 {@code pendingWrite} 已挂上缓冲却再也不会被续写——响应永久挂起。
     * JDK 对此的推荐做法就是对同一个 key 的 interestOps 复合操作加锁。</p>
     *
     * @param key 选择键
     */
    private static void addWriteInterest(SelectionKey key) {
        interestOps(key, SelectionKey.OP_WRITE, true);
    }

    /**
     * 摘除写兴趣（事件循环写尽后调用），与 {@link #addWriteInterest} 使用同一把锁。
     *
     * @param key 选择键
     */
    private static void clearWriteInterest(SelectionKey key) {
        interestOps(key, SelectionKey.OP_WRITE, false);
    }

    /**
     * 挂回读兴趣（worker 处理完本帧后调用），与其余兴趣操作共用 key 这把锁。
     *
     * @param key 选择键
     */
    private static void addReadInterest(SelectionKey key) {
        interestOps(key, SelectionKey.OP_READ, true);
    }

    /**
     * 摘除读兴趣（派发 worker 前调用），保证同一连接同时只有一个在途请求。
     *
     * @param key 选择键
     */
    private static void clearReadInterest(SelectionKey key) {
        interestOps(key, SelectionKey.OP_READ, false);
    }

    /**
     * 复合地置位/清除兴趣位，并对「键被并发取消」做防护。
     *
     * <p>{@code interestOps} 的「读当前位 → 改 → 写回」不是原子的，必须同锁；
     * 而连接可能已被 worker 线程并发关闭（{@code key.cancel()}），此时
     * {@code interestOps} 抛 {@link CancelledKeyException}。兴趣位对已注销的键
     * 没有意义，直接放弃即可——绝不能把异常抛给事件循环或 worker 的 finally：
     * 事件循环线程一旦被一条已关闭的连接打死，该 Selector 上所有连接的读写
     * 全部停摆（实测日志里 {@code jdk-tcp-io-0} 就是这样被杀掉的）。</p>
     *
     * @param key 选择键
     * @param op  兴趣位（{@link SelectionKey#OP_READ} / {@link SelectionKey#OP_WRITE}）
     * @param set true=置位；false=清除
     */
    private static void interestOps(SelectionKey key, int op, boolean set) {
        synchronized (key) {
            try {
                key.interestOps(set ? key.interestOps() | op : key.interestOps() & ~op);
            } catch (CancelledKeyException ignored) {
                // 连接已并发关闭：兴趣位无意义，放弃
            }
        }
    }

    /**
     * 处理Connection
     * @param socket 方法入参 socket
     */
    private void handleConnection(Socket socket) {
        String clientKey = socket.getRemoteSocketAddress().toString();
        log.debug("TCP 连接: {}", clientKey);

        // 原始 Socket 处理器：先于流式包装分流，让处理器拿到底层 Socket/SocketChannel
        //（例如需要切换非阻塞 NIO 的协议服务器）。连接预算与 socket 关闭由本分支的
        // finally 统一收口，与下方流式路径的语义一致。
        RawSocketHandler socketHandler = findSocketHandler(clientKey);
        if (socketHandler != null) {
            try {
                socketHandler.handle(socket);
            } catch (Exception e) {
                log.debug("TCP 原始连接处理异常: {}", e.getMessage());
            } finally {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // NOTHING
                }
                // 连接预算必须与 accept 期的 tryAcquireConnection() 严格配对
                releaseConnection();
            }
            return;
        }

        try (InputStream rawIn = socket.getInputStream();
             OutputStream rawOut = socket.getOutputStream()) {
            InputStream in = rawIn;
            OutputStream out = rawOut;
            // 快路径：未启用加密时仅一次 null 判断，零额外开销
            if (streamCodec != null) {
                try {
                    StreamCodec.Streams streams = streamCodec.open(rawIn, rawOut, false);
                    in = streams.in();
                    out = streams.out();
                } catch (IOException e) {
                    log.warn("TCP 加密握手失败，关闭连接 {}: {}", clientKey, e.getMessage());
                    return;
                }
            }

            // 帧式 + 传输加密：帧语义不变，只是收发都落在加解密流上
            if (frameHandler != null) {
                handleFrameConnection(in, out);
                return;
            }

            TcpHandler handler = findHandler(clientKey);
            if (handler != null) {
                if (fixedLengthEnabled && handler instanceof TcpMethod) {
                    ((TcpMethod) handler).handle(in, out);
                } else {
                    handler.handle(in, out);
                }
            } else {
                // 默认处理：回显（去 flush + ThreadLocal 缓冲复用，避免每次写刷 OS 缓冲与每连接分配）
                byte[] buffer = THREAD_LOCAL_BUFFER.get();
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    out.write(buffer, 0, bytesRead);
                }
                out.flush();
            }
        } catch (Exception e) {
            log.debug("TCP 连接处理异常: {}", e.getMessage());
        } finally {
            THREAD_LOCAL_BUFFER.remove();
            try {
                socket.close();
            } catch (IOException ignored) {
                // NOTHING
            }
            // 连接预算必须与 accept 期的 tryAcquireConnection() 严格配对
            releaseConnection();
        }
    }

    /**
     * 在解密流上按长度帧收发（帧式 + 传输加密）。
     *
     * <p>帧式原本走 NIO Selector 非阻塞读写，而 {@link StreamCodec} 的流加解密是
     * {@code InputStream/OutputStream} API，二者无法混用；因此加密时这条连接改由虚拟线程
     * 阻塞处理，帧格式（{@code [4B 大端长度][消息体]}）与明文路径完全一致，客户端无感。</p>
     *
     * @param in  解密输入流
     * @param out 加密输出流
     * @throws IOException 读写失败或帧长度非法
     */
    private void handleFrameConnection(InputStream in, OutputStream out) throws IOException {
        DataInputStream dataIn = new DataInputStream(in);
        DataOutputStream dataOut = new DataOutputStream(out);
        while (true) {
            int bodyLength;
            try {
                bodyLength = dataIn.readInt();
            } catch (EOFException eof) {
                // 对端正常关闭
                return;
            }
            if (bodyLength <= 0 || bodyLength > MAX_BODY_SIZE) {
                throw new IOException("Invalid body length: " + bodyLength);
            }
            byte[] body = new byte[bodyLength];
            dataIn.readFully(body);
            // frameHandler 是 volatile：每帧重新取值，运行期换 handler 立即生效
            TcpServerHandler handler = this.frameHandler;
            if (handler == null) {
                return;
            }
            byte[] response;
            try {
                response = handler.handle(body);
            } catch (Exception e) {
                log.error("Process request error", e);
                return;
            }
            if (response == null) {
                continue;
            }
            dataOut.writeInt(response.length);
            dataOut.write(response);
            dataOut.flush();
        }
    }

    /**
     * 查找Handler
     * @param clientKey 客户端键，不允许为 null
     * @return Tcp处理器 对象
     */
    private TcpHandler findHandler(String clientKey) {
        TcpHandler handler = handlers.get(clientKey);
        if (handler != null) {
            return handler;
        }
        for (Map.Entry<String, TcpHandler> entry : handlers.entrySet()) {
            if ("*".equals(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 注册 TCP 处理器。
     *
     * @param name    处理器名称（"*" 表示匹配所有连接）
     * @param handler 处理器
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer registerHandler(String name, TcpHandler handler) {
        handlers.put(name, handler);
        return this;
    }

    /**
     * 注册原始 Socket 处理器。
     *
     * <p>命中的连接不再走 {@link TcpHandler} 流式路径，而是在读取任何字节前
     * 把原始 {@link Socket} 交给处理器，便于其通过 {@code socket.getChannel()}
     * 拿到底层 {@link java.nio.channels.SocketChannel} 自行接管非阻塞 IO。</p>
     *
     * @param name    处理器名称（"*" 表示匹配所有连接）
     * @param handler 处理器
     * @return 当前服务器实例，支持链式调用
     */
    public JdkTcpServer registerSocketHandler(String name, RawSocketHandler handler) {
        socketHandlers.put(name, handler);
        return this;
    }

    /**
     * 查找原始 Socket 处理器（精确键优先，其次通配 "*"）。
     *
     * @param clientKey 客户端键
     * @return 处理器，无匹配返回 null
     */
    private RawSocketHandler findSocketHandler(String clientKey) {
        RawSocketHandler handler = socketHandlers.get(clientKey);
        if (handler != null) {
            return handler;
        }
        for (Map.Entry<String, RawSocketHandler> entry : socketHandlers.entrySet()) {
            if ("*".equals(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 接收固定长度的数据帧（处理粘包）。
     *
     * @param in   输入流
     * @param size 期望的帧大小
     * @return 完整的帧数据，如果流结束返回 null
     * @throws IOException IO 异常
     */
    public static byte[] receiveFrame(InputStream in, int size) throws IOException {
        byte[] frame = new byte[size];
        int offset = 0;
        while (offset < size) {
            int read = in.read(frame, offset, size - offset);
            if (read == -1) {
                return null;
            }
            offset += read;
        }
        return frame;
    }

    /**
     * 静态重载：使用显式配置参数接收带长度字段的帧（接口默认方法可用）。
     *
     * @param in                       输入流
     * @param lengthFieldOffset        长度字段偏移
     * @param lengthFieldLength        长度字段长度
     * @param lengthAdjustment         长度调整
     * @param lengthIncludesHeaderCount 是否包含头部长度（1/0）
     * @return 完整的帧数据
     * @throws IOException IO 异常
     */
    public static byte[] receiveFrame(InputStream in, int lengthFieldOffset, int lengthFieldLength,
                                       int lengthAdjustment, int lengthIncludesHeaderCount) throws IOException {
        byte[] header = new byte[lengthFieldOffset + lengthFieldLength];
        int offset = 0;
        while (offset < header.length) {
            int read = in.read(header, offset, header.length - offset);
            if (read == -1) {
                return null;
            }
            offset += read;
        }

        int frameLength = parseLength(header, lengthFieldOffset, lengthFieldLength);
        frameLength += lengthAdjustment;

        int dataLength = frameLength - lengthIncludesHeaderCount;
        if (dataLength <= 0) {
            return null;
        }

        byte[] data = new byte[dataLength];
        int read = in.read(data);
        while (read < dataLength) {
            int n = in.read(data, read, dataLength - read);
            if (n == -1) {
                break;
            }
            read += n;
        }
        if (lengthIncludesHeaderCount == 1) {
            byte[] full = new byte[header.length + data.length];
            System.arraycopy(header, 0, full, 0, header.length);
            System.arraycopy(data, 0, full, header.length, data.length);
            return full;
        }
        return data;
    }

    /**
     * 接收带长度字段的帧（处理粘包）。
     *
     * @param in 输入流
     * @return 完整的帧数据，如果流结束返回 null
     * @throws IOException IO 异常
     */
    public byte[] receiveFrame(InputStream in) throws IOException {
        // 读取长度字段
        int headerSize = lengthIncludesHeaderCount;
        byte[] header = new byte[lengthFieldOffset + lengthFieldLength];
        int offset = 0;
        while (offset < header.length) {
            int read = in.read(header, offset, header.length - offset);
            if (read == -1) {
                return null;
            }
            offset += read;
        }

        // 解析长度字段
        int frameLength = parseLength(header, lengthFieldOffset, lengthFieldLength);
        frameLength += lengthAdjustment;

        // 读取帧数据（减去头部）
        int dataLength = frameLength - headerSize;
        if (dataLength <= 0) {
            return null;
        }

        byte[] data = new byte[dataLength];
        offset = 0;
        while (offset < dataLength) {
            int read = in.read(data, offset, dataLength - offset);
            if (read == -1) {
                return null;
            }
            offset += read;
        }

        // 返回完整帧（含头部）
        ByteBuffer buffer = ByteBuffer.allocate(headerSize + dataLength);
        buffer.put(header);
        buffer.put(data);
        return buffer.array();
    }

    /**
     * 解析长度字段。
     *
     * @param bytes       包含长度字节的数组
     * @param offset      长度字段偏移量
     * @param fieldLength 长度字段字节数
     * @return 解析出的长度值
     */
    private static int parseLength(byte[] bytes, int offset, int fieldLength) {
        switch (fieldLength) {
            case 1:
                return bytes[offset] & 0xFF;
            case 2:
                return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
            case 4:
                return ((bytes[offset] & 0xFF) << 24) |
                        ((bytes[offset + 1] & 0xFF) << 16) |
                        ((bytes[offset + 2] & 0xFF) << 8) |
                        (bytes[offset + 3] & 0xFF);
            default:
                throw new IllegalArgumentException("Unsupported length field length: " + fieldLength);
        }
    }

    /**
     * 注册 TCP 处理器（链式调用）。
     *
     * @param handler 处理器
     * @return 当前服务器实例
     */
    public JdkTcpServer handler(TcpHandler handler) {
        return registerHandler("*", handler);
    }

    /**
     * TCP 处理器接口。
     */
    @FunctionalInterface
    public interface TcpHandler {
        /**
         * 处理 TCP 连接。
         *
         * @param in  输入流
         * @param out 输出流
         */
        void handle(InputStream in, OutputStream out) throws Exception;
    }

    /**
     * 原始 Socket 处理器接口：在流式包装前接管连接。
     *
     * <p>与 {@link TcpHandler} 的区别：处理器拿到的是原始 {@link Socket}，
     * 可通过 {@code socket.getChannel()} 访问底层 {@link java.nio.channels.SocketChannel}
     * （例如切换非阻塞模式接入自管 Selector）。处理器返回或抛异常后，
     * 服务器负责关闭 socket 并归还连接预算。</p>
     */
    @FunctionalInterface
    public interface RawSocketHandler {
        /**
         * 处理一条原始 TCP 连接。
         *
         * @param socket 已接入的 TCP 连接
         * @throws Exception 处理异常（由服务器兜底记录并关闭连接）
         */
        void handle(Socket socket) throws Exception;
    }

    /**
     * TCP 帧处理方法（支持粘包处理）。
     *
     * <p>当启用了粘包处理时，使用此接口代替 TcpHandler。
     * 可以通过 {@link #receiveFrame} 或 {@link #receiveFrame(InputStream, int)} 方法获取完整的数据帧。</p>
     *
     * <h3>示例：固定长度协议</h3>
     * <pre>{@code
     * server.setPacketLength(10)
     *       .handler(new TcpMethod() {
     *           @Override
     *           public void handle(InputStream in, OutputStream out) throws Exception {
     *               byte[] msg;
     *               while ((msg = receiveFrame(in, 10)) != null) {
     *                   out.write(msg);
     *                   out.flush();
     *               }
     *           }
     *       });
     * }</pre>
     *
     * <h3>示例：长度字段协议</h3>
     * <pre>{@code
     * server.setLengthFieldOffset(0)
     *       .setLengthFieldLength(2)
     *       .handler(new TcpMethod() {
     *           @Override
     *           public void handle(InputStream in, OutputStream out) throws Exception {
     *               byte[] frame;
     *               while ((frame = receiveFrame(in)) != null) {
     *                   // frame 包含头部 + 数据
     *                   out.write(frame);
     *                   out.flush();
     *               }
     *           }
     *       });
     * }</pre>
     */
    public interface TcpMethod extends TcpHandler {
        /**
         * 接收固定长度的数据帧。
         *
         * @param in   输入流
         * @param size 期望的帧大小
         * @return 完整的帧数据
         * @throws IOException IO 异常
         */
        default byte[] receiveFrame(InputStream in, int size) throws IOException {
            return JdkTcpServer.receiveFrame(in, size);
        }

        /**
         * 接收带长度字段的帧。
         *
         * @param in 输入流
         * @return 完整的帧数据
         * @throws IOException IO 异常
         */
        default byte[] receiveFrame(InputStream in) throws IOException {
            return JdkTcpServer.receiveFrame(in, 0, 4, 0, 1);
        }
    }

    /**
     * 连接级粘包拼帧上下文。
     */
    private static class Attachment {

        /**
         * 连接级读缓冲（懒分配）：长度头与消息体共用同一次 read 的结果，
         * 避免旧实现「先读 4 字节头、再为体分配新缓冲读体」的每帧两次系统调用。
         *
         * <p>写模式下有效数据为 {@code [0, position)}，下一帧从 {@code position}
         * 处开始；不足一帧时 compact 后继续 read 补数据。</p>
         */
        ByteBuffer readBuf;

        /**
         * 归属的 IO Selector（用于 keyFor 关闭连接时定位注册表）
         */
        final Selector ioSelector;

        /**
         * 当前帧的消息体长度（{@link #readFrame} 解析出完整帧后写入）
         */
        int bodyLen;

        /**
         * 未写完的响应字节（非阻塞写入的剩余部分，注册 OP_WRITE 后由事件循环续写）。
         *
         * <p>取代旧实现的 {@code while (hasRemaining()) { write; Thread.yield(); }} 忙等：
         * 对端不读时忙等会烧满一个核且永不超时，而这里只是挂起一次、等内核通知可写。</p>
         *
         * <p>由 worker 线程写、IO Selector 线程读，必须 volatile 保证跨线程可见：
         * 否则续写线程可能永远看不到挂起的 buffer，响应被静默丢弃。</p>
         */
        volatile ByteBuffer pendingWrite;

        /**
         * 是否有 worker 正在处理本连接的请求（doRead 派发前置 true，worker finally 清 false）。
         *
         * <p>读兴趣的挂回由两方竞争完成：worker 完成时、flush 排空未写完的响应时。
         * 门控条件是「无 worker 在途 && pendingWrite 为空」。两个判定点分别在不同线程，
         * 必须由同一个 {@code synchronized (key)} 串行化，否则会交错成双跳过（连接停摆）
         * 或双放行（下一帧与在途 worker 并发写同一通道）。本字段是该判定的输入之一。</p>
         */
        volatile boolean workerInFlight;

        /**
         * worker 在途期间是否已因「新数据到达」而摘除读兴趣。
         *
         * <p>不派发前无条件摘读兴趣，而是让读兴趣保持注册：请求-响应式协议在
         * worker 处理期间通常没有新数据，此时下一条请求到达会自然唤醒 Selector，
         * 省掉 worker 完成后的 {@code wakeup()} 与一次兴趣位往返。只有数据真的
         * 在 worker 在途时到达（流水线/批量发送），事件循环才摘读兴趣并在
         * worker 完成后挂回，避免 level-triggered Selector 空转。</p>
         */
        volatile boolean readCleared;

        /**
         * 连接预算是否已归还：关闭可能同时发生在 IO 线程与 worker 线程，
         * 用 CAS 保证 {@code releaseConnection()} 严格只调用一次。
         */
        final AtomicBoolean budgetReleased = new AtomicBoolean();

        /**
         * 创建连接级拼帧上下文。
         * @param ioSelector 归属的 IO Selector
         * @return 返回值
        */
        Attachment(Selector ioSelector) {
            this.ioSelector = ioSelector;
        }

        /**
         * 从读缓冲取出当前帧的消息体（复制成独立数组），并把后续未消费字节移到缓冲头部。
         *
         * <p>调用前提：{@link #readFrame} 已解析出完整帧，{@link #bodyLen} 有效。</p>
         *
         * @return 帧体字节
         */
        byte[] takeBody() {
            int len = bodyLen;
            byte[] body = new byte[len];
            // 绝对批量读：不影响 position，随后统一前移
            readBuf.get(HEADER_SIZE, body, 0, len);
            int end = HEADER_SIZE + len;
            int remaining = readBuf.position() - end;
            if (remaining > 0) {
                // 同一读事件里攒下的后续帧前移，保持「下一帧从 0 开始」的不变式；
                // 一请求一响应时 remaining 恒为 0，不产生任何拷贝。
                System.arraycopy(readBuf.array(), end, readBuf.array(), 0, remaining);
            }
            readBuf.position(remaining);
            return body;
        }

        /**
         * 读缓冲里是否已有下一条完整帧（同一读事件里到达的流水线帧）。
         *
         * @return true 表示可直接派发下一帧，无需再 read
         */
        boolean hasBufferedFrame() {
            ByteBuffer buf = readBuf;
            if (buf == null || buf.position() < HEADER_SIZE) {
                return false;
            }
            int len = buf.getInt(0);
            return len > 0 && len <= MAX_BODY_SIZE && buf.position() >= HEADER_SIZE + len;
        }
    }}