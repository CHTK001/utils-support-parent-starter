package com.chua.netty.support.server;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.io.TransportFamily;
import com.chua.common.support.spi.annotations.Spi;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.ServerChannel;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.util.ReferenceCountUtil;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Netty 的 HTTP/1.1 服务器实现（无 Vert.x）。
 *
 * <p>传输层优先选择 {@code epoll}（Linux 且原生库可用），否则回落到 JDK NIO；
 * 生命周期、过滤器链、并发闸门、指标全部复用 {@link AbstractServer}。请求处理默认
 * 投递到虚拟线程，避免阻塞事件循环；设置 {@code inlineDispatch=true} 时在事件循环
 * 内联执行（适合非阻塞 handler，压测可对齐 raw Netty）。</p>
 *
 * @author CH
 * @since 4.0.0.55
 */
@Slf4j
@Spi({"netty", "netty-http"})
public class NettyHttpServer extends AbstractServer {

    private EventLoopGroup boss;
    private EventLoopGroup worker;
    private Channel serverChannel;
    private ExecutorService executor;
    private boolean epoll;

    /**
     * 头名校验开关（一次读取，避免每连接读 {@code System.getProperty}）。
     *
     * <p>Netty 的 {@code HttpServerCodec} 默认开启头名校验（逐字符 token 表查询）。本仓
     * NIO/AIO 的参考实现只按冒号与 OWS 切分、不做 token 校验，为保持「同一能力一套口径」
     * 且经实测确有收益（3 核 Linux、64 连接 depth=4、1 KiB：开启 126,183 RPS / 26.69 µs，
     * 关闭 142,880 RPS / 23.44 µs，**+13.2% / −12.2%**），这里缺省关闭。</p>
     *
     * <p>对公网入口若需要 Netty 的严格头名校验，用
     * {@code -Dplugin.netty.http.validate-headers=true} 打开（代价见上）。</p>
     */
    private static final boolean VALIDATE_HEADERS =
            Boolean.parseBoolean(System.getProperty("plugin.netty.http.validate-headers", "false"));

    /**
     * 解码器首块初始缓冲（Netty 默认 128 字节）。
     *
     * <p>1 KiB 请求的「请求行 + 头块」约 200~400 字节，128 起步要经历 2 次扩容拷贝；
     * 提到 1024 让绝大多数请求一次分配到位（超出时仍按 Netty 的倍增策略扩容）。</p>
     */
    private static final int INITIAL_BUFFER =
            Integer.getInteger("plugin.netty.http.initial-buffer", 1024);

    public NettyHttpServer(ServerSetting setting) {
        super(setting);
    }

    @Override
    protected void doStart() {
        rejectStreamEncryption("Netty HTTP 当前未接 TLS；请前置 TLS 终止或改用支持 ServerSetting#ssl 的实现");
        epoll = !isWindows() && epollAvailable();
        int workers = setting.resolveEventLoops();
        boss = newEventLoopGroup(setting.resolveBossThreads(), epoll);
        worker = newEventLoopGroup(workers, epoll);
        executor = Executors.newVirtualThreadPerTaskExecutor();

        int aggregatorMax = (int) Math.min(1024L * 1024 * 1024,
                Math.max(8192L, setting.getMaxRequestSize()));
        ServerBootstrap bootstrap = new ServerBootstrap()
                .group(boss, worker)
                .channel(channelClass(epoll))
                .option(ChannelOption.SO_BACKLOG, setting.resolveBacklog(65536))
                .option(ChannelOption.SO_REUSEADDR, setting.isSoReuseAddr())
                .childOption(ChannelOption.TCP_NODELAY, setting.isTcpNoDelay())
                .childOption(ChannelOption.SO_KEEPALIVE, true)
                .childOption(ChannelOption.SO_RCVBUF, setting.resolveSoRcvBuf(
                        Math.max(setting.getBufferSize(), 16384)))
                .childOption(ChannelOption.SO_SNDBUF, setting.resolveSoSndBuf(
                        Math.max(setting.getBufferSize(), 16384)))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        if (!tryAcquireConnection()) {
                            channel.close();
                            return;
                        }
                        channel.closeFuture().addListener(future -> releaseConnection());
                        channel.pipeline().addLast(new HttpServerCodec(4096, 8192, 8192,
                                VALIDATE_HEADERS, INITIAL_BUFFER));
                        // 流式请求体分流：命中阈值时在聚合器之前接管 HttpContent，
                        // 未命中则原样透传给聚合器（既有全量路径零变化）
                        channel.pipeline().addLast(new HttpStreamSplitHandler());
                        channel.pipeline().addLast(new HttpObjectAggregator(aggregatorMax));
                        channel.pipeline().addLast(new NettyHttpHandler());
                    }
                });

        try {
            serverChannel = bootstrap.bind(setting.getHost(), setting.getPort()).sync().channel();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            shutdownGroups();
            throw new RuntimeException("Netty HTTP 服务启动被中断", e);
        } catch (RuntimeException e) {
            shutdownGroups();
            throw e;
        }
        if (serverChannel.localAddress() instanceof InetSocketAddress address) {
            setting.setPort(address.getPort());
        }
        log.info("Netty HttpServer started on {}:{} (epoll={}, workers={}, inlineDispatch={})",
                setting.getHost(), setting.getPort(), epoll, workers, setting.isInlineDispatch());
    }

    @Override
    protected void doStop() {
        if (serverChannel != null) {
            serverChannel.close().syncUninterruptibly();
            serverChannel = null;
        }
        shutdownGroups();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        log.info("Netty HttpServer stopped");
    }

    @Override
    protected void doStopAccepting() {
        if (serverChannel != null) {
            serverChannel.close();
        }
    }

    private void shutdownGroups() {
        if (boss != null) {
            boss.shutdownGracefully(0, 1, TimeUnit.SECONDS);
            boss = null;
        }
        if (worker != null) {
            worker.shutdownGracefully(0, 1, TimeUnit.SECONDS);
            worker = null;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /**
     * 请求内容可能被响应零拷贝视图引用，必须等写出完成后再释放。
     *
     * <p>普通全量路径与流式分流路径共用（两个内部类都引用），所以放在外层。</p>
     *
     * @param retained       保留的请求
     * @param serverResponse 当前响应
     */
    private void release(FullHttpRequest retained, NettyServerResponse serverResponse) {
        ChannelFuture write = serverResponse.lastWrite();
        if (write == null) {
            ReferenceCountUtil.release(retained);
        } else {
            write.addListener(future -> ReferenceCountUtil.release(retained));
        }
    }

    /**
     * 探测 Netty epoll 是否可用（类与原生库都在时返回 true）。
     *
     * <p>用反射而非编译期依赖，避免给模块强绑 epoll 版本；缺失时自动回落 JDK NIO。</p>
     *
     * @return true 表示可用 epoll
     */
    private static boolean epollAvailable() {
        try {
            Class<?> epoll = ReflectUtils.loadClass("io.netty.channel.epoll.Epoll");
            return (Boolean) ReflectUtils.getMethod(epoll, "isAvailable").invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /**
     * 创建事件循环组；epoll 不可实例化时直接失败，不静默混合传输。
     *
     * @param threads 线程数
     * @param epoll   是否 epoll
     * @return 事件循环组
     */
    private static EventLoopGroup newEventLoopGroup(int threads, boolean epoll) {
        if (!epoll) {
            return new NioEventLoopGroup(threads);
        }
        try {
            Class<?> group = ReflectUtils.loadClass("io.netty.channel.epoll.EpollEventLoopGroup");
            return (EventLoopGroup) ReflectUtils.newInstance(group.getConstructor(int.class), threads);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("epoll 可用但无法实例化 EpollEventLoopGroup", e);
        }
    }

    /**
     * 取服务端 channel 类型。
     *
     * @param epoll 是否 epoll
     * @return channel 类型
     */
    @SuppressWarnings("unchecked")
    private static Class<? extends ServerChannel> channelClass(boolean epoll) {
        if (!epoll) {
            return NioServerSocketChannel.class;
        }
        try {
            return (Class<? extends ServerChannel>)
                    ReflectUtils.loadClass("io.netty.channel.epoll.EpollServerSocketChannel");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("epoll 可用但缺少 EpollServerSocketChannel", e);
        }
    }

    /**
     * 当前实例是否使用 epoll 传输。
     *
     * @return true 表示 epoll
     */
    public boolean isEpoll() {
        return epoll;
    }

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }

    @Override
    protected TransportFamily transportFamily() {
        return TransportFamily.NETTY;
    }

    /**
     * 流式请求体分流器（位于 {@link HttpObjectAggregator} 之前）。
     *
     * <p>命中「{@code streamBody} 开启且 Content-Length 超过阈值」时，本处理器接管该请求的
     * {@code HttpRequest}/{@code HttpContent}，把体按段投进 {@code BodyChannel} 并在独立线程上
     * 执行 handler；通道满则 {@code autoRead=false} 背压，消费方腾空后再恢复。
     * 未命中的请求原样 {@code fireChannelRead} 交给聚合器，既有全量路径行为不变。</p>
     */
    private final class HttpStreamSplitHandler extends io.netty.channel.ChannelInboundHandlerAdapter {

        /** 当前正在流式接收的请求（事件循环内访问）。 */
        private NettyServerRequest streaming;

        /** 通道满时暂存的内容段（已 retain；FIFO，投递成功后释放，乱序投递会破坏体序）。 */
        private final java.util.ArrayDeque<io.netty.buffer.ByteBuf> pending =
                new java.util.ArrayDeque<>(8);

        /** 背压期间累计暂存的字节数（防一条慢连接占用无限内存）。 */
        private int pendingBytes;

        /** 背压暂停读的最大积压上限。 */
        private static final int MAX_PENDING_BYTES = 64 * 1024 * 1024;

        /** 体已收完但还有 pending 未投递。 */
        private boolean finishDeferred;

        /** 流式 handler 仍在跑（期间不接受新请求，避免同一连接上并发处理两条）。 */
        private volatile boolean streamActive;

        @Override
        public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof io.netty.handler.codec.http.HttpRequest req) {
                if (streamActive) {
                    // 同一连接在上一条流式请求处理中还收到新请求（pipelining）：
                    // 保序处理需要排队，当前不支持——直接断开，避免两条并发处理
                    log.warn("Netty 流式请求处理中出现 pipeline 请求，关闭连接");
                    io.netty.util.ReferenceCountUtil.release(msg);
                    ctx.close();
                    return;
                }
                long len = io.netty.handler.codec.http.HttpUtil.getContentLength(req, 0L);
                if (setting.isStreamBody() && len > setting.getStreamBodyThreshold()) {
                    begin(ctx, req);
                    io.netty.util.ReferenceCountUtil.release(req);
                    return;
                }
                ctx.fireChannelRead(req);
                return;
            }
            if (msg instanceof io.netty.handler.codec.http.HttpContent content && streaming != null) {
                onContent(ctx, content);
                return;
            }
            ctx.fireChannelRead(msg);
        }

        /**
         * 进入流式：造一个只带头的空请求给 {@link NettyServerRequest} 复用头解析，
         * 并立刻在独立线程上跑 handler（它会阻塞读流）。
         */
        private void begin(io.netty.channel.ChannelHandlerContext ctx,
                           io.netty.handler.codec.http.HttpRequest req) {
            io.netty.handler.codec.http.DefaultFullHttpRequest shell =
                    new io.netty.handler.codec.http.DefaultFullHttpRequest(
                            req.protocolVersion(), req.method(), req.uri(),
                            io.netty.buffer.Unpooled.EMPTY_BUFFER);
            shell.headers().set(req.headers());
            NettyServerRequest serverRequest =
                    new NettyServerRequest(shell, ctx.channel(), setting.getCharset());
            serverRequest.enableBodyStream(8);
            streaming = serverRequest;
            streamActive = true;
            serverRequest.bodyChannel().setOnSpaceAvailable(
                    () -> ctx.executor().execute(() -> drain(ctx)));
            NettyServerResponse serverResponse = new NettyServerResponse(ctx, shell);
            // 响应头写定时按「体是否已消费完」复判 keep-alive（体未读完必须 Connection: close）
            serverResponse.bindBodyOwner(serverRequest);
            executor.execute(() -> {
                try {
                    handleRequest(serverRequest, serverResponse);
                } catch (Throwable failure) {
                    log.warn("Netty 流式请求处理异常: {}", failure.getMessage(), failure);
                    if (!serverResponse.isCommitted()) {
                        serverResponse.sendError(500, "Internal Server Error");
                    }
                } finally {
                    if (!serverResponse.isEnded()) {
                        serverResponse.end();
                    }
                    // 体没读完就不能复用连接：残体还在路上，复用会被当成下一条请求
                    boolean consumed = serverRequest.isBodyConsumed();
                    release(shell, serverResponse);
                    if (!consumed) {
                        ctx.close();
                    }
                    streamActive = false;
                }
            });
        }

        /** 收一段体：通道能直接收就投递，否则整段保留（不丢字节）等消费方腾空后补投。 */
        private void onContent(io.netty.channel.ChannelHandlerContext ctx,
                               io.netty.handler.codec.http.HttpContent content) {
            boolean last = content instanceof io.netty.handler.codec.http.LastHttpContent;
            boolean keep = false;
            if (content.content().isReadable()) {
                if (pending.isEmpty() && streaming.offerBytes(content.content())) {
                    // 直接投递成功
                } else {
                    keep = true;
                }
            }
            if (!keep) {
                io.netty.util.ReferenceCountUtil.release(content);
                if (last) {
                    completeBody();
                }
                return;
            }
            io.netty.buffer.ByteBuf chunk = content.content().retain();
            io.netty.util.ReferenceCountUtil.release(content);
            pending.add(chunk);
            pendingBytes += chunk.readableBytes();
            if (pendingBytes > MAX_PENDING_BYTES) {
                // 积压超限：慢消费者，拒绝继续（避免占爆内存）
                streaming.failBodyStream(new java.io.IOException("流式请求体积压超限"));
                streaming = null;
                releaseAllPending();
                ctx.close();
                return;
            }
            ctx.channel().config().setAutoRead(false);
            if (last) {
                finishDeferred = true;
            }
        }

        /** 体收完：标 finish 并释放分流器状态（后续请求回到聚合器）。 */
        private void completeBody() {
            NettyServerRequest req = streaming;
            if (req != null) {
                req.finishBodyStream();
            }
            streaming = null;
            finishDeferred = false;
        }

        /** 消费方腾空后：按序补投 pending、必要时补 finish，并恢复读。 */
        private void drain(io.netty.channel.ChannelHandlerContext ctx) {
            while (!pending.isEmpty()) {
                io.netty.buffer.ByteBuf chunk = pending.peek();
                int len = chunk.readableBytes();
                if (!streaming.offerBytes(chunk)) {
                    return; // 仍满，等消费方再腾一块
                }
                io.netty.util.ReferenceCountUtil.release(pending.poll());
                pendingBytes -= len;
                if (streaming == null) {
                    // completeBody 在投递最后一段时执行，pending 应已清空
                    return;
                }
            }
            if (finishDeferred) {
                completeBody();
            }
            if (ctx.channel().isActive()) {
                ctx.channel().config().setAutoRead(true);
            }
        }

        private void releaseAllPending() {
            io.netty.buffer.ByteBuf chunk;
            while ((chunk = pending.poll()) != null) {
                io.netty.util.ReferenceCountUtil.release(chunk);
            }
            pendingBytes = 0;
            finishDeferred = false;
        }

        @Override
        public void channelInactive(io.netty.channel.ChannelHandlerContext ctx) throws Exception {
            if (streaming != null) {
                streaming.failBodyStream(new java.io.IOException("连接已关闭"));
                streaming = null;
            }
            releaseAllPending();
            streamActive = false;
            super.channelInactive(ctx);
        }

        @Override
        public void exceptionCaught(io.netty.channel.ChannelHandlerContext ctx, Throwable cause) {
            if (streaming != null) {
                streaming.failBodyStream(new java.io.IOException("连接异常: " + cause.getMessage()));
                streaming = null;
            }
            releaseAllPending();
            streamActive = false;
            ctx.close();
        }
    }

    private final class NettyHttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
        private NettyServerRequest cachedRequest;
        private NettyServerResponse cachedResponse;
        private volatile boolean busy;

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
            if (!ctx.channel().isActive()) {
                return;
            }
            FullHttpRequest retained = request.retain();
            boolean inline = setting.isInlineDispatch();
            NettyServerRequest serverRequest;
            NettyServerResponse serverResponse;
            // 仅 inline 路径复用对象；vthread 异步派发下复用会与写出/释放竞态。
            if (inline && !busy && cachedRequest != null) {
                serverRequest = cachedRequest;
                serverRequest.reset(retained, ctx.channel());
                serverResponse = cachedResponse;
                serverResponse.reset(ctx, retained);
            } else {
                serverRequest = new NettyServerRequest(retained, ctx.channel(), setting.getCharset());
                serverResponse = new NettyServerResponse(ctx, retained);
                if (inline && !busy) {
                    cachedRequest = serverRequest;
                    cachedResponse = serverResponse;
                }
            }
            if (inline) {
                handle(ctx, retained, serverRequest, serverResponse);
            } else {
                busy = true;
                try {
                    executor.execute(() -> {
                        try {
                            handle(ctx, retained, serverRequest, serverResponse);
                        } finally {
                            busy = false;
                        }
                    });
                } catch (RuntimeException rejected) {
                    busy = false;
                    release(retained, serverResponse);
                    ctx.close();
                }
            }
        }

        private void handle(ChannelHandlerContext ctx, FullHttpRequest retained,
                            NettyServerRequest serverRequest, NettyServerResponse serverResponse) {
            try {
                handleRequest(serverRequest, serverResponse);
            } catch (Throwable failure) {
                log.warn("Netty HTTP 请求处理异常: {}", failure.getMessage(), failure);
                if (!serverResponse.isCommitted()) {
                    serverResponse.sendError(500, "Internal Server Error");
                }
            } finally {
                if (!serverResponse.isEnded()) {
                    serverResponse.end();
                }
                release(retained, serverResponse);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }
}
