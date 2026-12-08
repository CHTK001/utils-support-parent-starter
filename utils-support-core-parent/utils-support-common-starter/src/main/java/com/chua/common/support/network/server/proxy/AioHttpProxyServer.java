package com.chua.common.support.network.server.proxy;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.charset.StandardCharsets;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.ArrayUtils;
import com.chua.common.support.utils.ObjectUtils;

/**
 * AIO 正向 HTTP 代理 —— 纯非阻塞响应式实现(Proactor/IOCP)。
 * 支持 CONNECT 隧道、绝对 URI 转发、Content-Length 体、Keep-Alive 循环。
 * 限制:v1 不支持 chunked 体。
 * @author CH
 * @since 2026/08/24
 */
@Slf4j
@Spi({"aio-http-proxy"})
public class AioHttpProxyServer extends AbstractServer {

    /**
     * 握手队列最小长度（等价于「用平台允许的最大队列」，内核按 somaxconn 截断）。
     */
    private static final int MIN_BACKLOG = 65536;

    /**
     * 监听通道
     */
    private AsynchronousServerSocketChannel serverChannel;
    /**
     * IOCP 线程组
     */
    private AsynchronousChannelGroup group;

    /**
     * 后端空闲连接池(target -> 空闲通道列表,复用避免每次 connect)
     */
    private final java.util.concurrent.ConcurrentHashMap<String,
            java.util.Deque<AsynchronousSocketChannel>> BACKEND_POOL =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 16K 直接中转缓冲池(Pump/LimitedRelay 复用,避免每连接原生内存分配)。
     */
    private static final java.util.concurrent.ConcurrentLinkedQueue<ByteBuffer> RELAY_BUF_POOL =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * 中转缓冲池上限,超出后交由 GC 释放原生内存。
     */
    private static final int RELAY_BUF_POOL_MAX = 64;

    /**
     * 数字转 ASCII 的线程本地暂存（20 位足够 long）。
     */
    private static final ThreadLocal<byte[]> TL_DIGITS = ThreadLocal.withInitial(() -> new byte[20]);

    /**
     * 从池中取 16K 直接缓冲,池空则新分配。
     *
     * @return 直接缓冲
     */
    private static ByteBuffer acquireRelayBuf() {
        ByteBuffer buf = RELAY_BUF_POOL.poll();
        return buf != null ? buf : ByteBuffer.allocateDirect(16384);
    }

    /**
     * 归还 16K 直接缓冲(仅空闲时调用;池满则丢弃交由 GC 释放)。
     *
     * @param buf 待归还缓冲
     */
    private static void releaseRelayBuf(ByteBuffer buf) {
        if (buf != null && RELAY_BUF_POOL.size() < RELAY_BUF_POOL_MAX) {
            buf.clear();
            RELAY_BUF_POOL.offer(buf);
        }
    }

    /**
     * 从池中取或新建后端连接
     */
    private void acquireBackend(String hostKey, InetSocketAddress addr,
                                java.util.function.Consumer<AsynchronousSocketChannel> onDone,
                                java.util.function.Consumer<Throwable> onError) {
        var q = BACKEND_POOL.get(hostKey);
        if (q != null) {
            AsynchronousSocketChannel ch;
            while ((ch = q.poll()) != null) {
                if (ch.isOpen()) {
                    onDone.accept(ch);
                    return;
                }
                closeQuietly(ch);
            }
        }
        connectAsync(addr, onDone, onError);
    }

    /**
     * 用完归还到池(仅健康时)
     * @param hostKey 主机键，不允许为 null
     * @param ch 方法入参 ch
     */
    private void returnBackend(String hostKey, AsynchronousSocketChannel ch) {
        if (ch != null && ch.isOpen()) {
            BACKEND_POOL.computeIfAbsent(hostKey, k -> Wraps.deque())
                    .offer(ch);
        } else {
            closeQuietly(ch);
        }
    }

    /**
     * 将 ASCII 字符串写入字节数组。
     *
     * @param buf 目标数组
     * @param p   写入位置
     * @param s   ASCII 字符串
     * @return 写入后的位置
     */
    private static int writeAscii(byte[] buf, int p, String s) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            buf[p++] = (byte) s.charAt(i);
        }
        return p;
    }

    /**
     * 写入 CRLF。
     *
     * @param buf 目标数组
     * @param p   写入位置
     * @return 写入后的位置
     */
    private static int writeCrlf(byte[] buf, int p) {
        buf[p++] = '\r';
        buf[p++] = '\n';
        return p;
    }

    /**
     * 将 int 以十进制写入字节数组。
     *
     * @param buf 目标数组
     * @param p   写入位置
     * @param v   数值
     * @return 写入后的位置
     */
    private static int writeIntAscii(byte[] buf, int p, int v) {
        return writeLongAscii(buf, p, v);
    }

    /**
     * 将 long 以十进制写入字节数组。
     *
     * @param buf 目标数组
     * @param p   写入位置
     * @param v   数值
     * @return 写入后的位置
     */
    private static int writeLongAscii(byte[] buf, int p, long v) {
        if (v == 0) {
            buf[p++] = '0';
            return p;
        }
        if (v < 0) {
            buf[p++] = '-';
            v = -v;
        }
        // 最长 19 位，够 long 用
        byte[] tmp = TL_DIGITS.get();
        int i = tmp.length;
        while (v > 0) {
            tmp[--i] = (byte) ('0' + (v % 10));
            v /= 10;
        }
        int n = tmp.length - i;
        System.arraycopy(tmp, i, buf, p, n);
        return p + n;
    }

    /**
     * 查找 {@code \r\n} 的位置。
     *
     * @param s   源串
     * @param from 起始下标
     * @param to   结束下标（不含）
     * @return CRLF 中 CR 的下标，未找到返回 -1
     */
    private static int indexOfCrlf(String s, int from, int to) {
        for (int i = from; i + 1 < to; i++) {
            if (s.charAt(i) == '\r' && s.charAt(i + 1) == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * ASCII 大小写不敏感前缀比较（整段字符串）。
     *
     * @param s      源串
     * @param prefix 前缀
     * @return 是否匹配
     */
    private static boolean startsWithAsciiIgnoreCase(String s, String prefix) {
        return startsWithAsciiIgnoreCase(s, 0, s.length(), prefix);
    }

    /**
     * ASCII 大小写不敏感前缀比较（指定区间）。
     *
     * @param s      源串
     * @param from   起始下标
     * @param to     结束下标（不含）
     * @param prefix 前缀
     * @return 是否匹配
     */
    private static boolean startsWithAsciiIgnoreCase(String s, int from, int to, String prefix) {
        int n = prefix.length();
        if (to - from < n) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (asciiLower(s.charAt(from + i)) != asciiLower(prefix.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * ASCII 大小写不敏感包含判断（指定区间）。
     *
     * @param s    源串
     * @param from 起始下标
     * @param to   结束下标（不含）
     * @param word 目标串
     * @return 是否包含
     */
    private static boolean containsAsciiIgnoreCase(String s, int from, int to, String word) {
        int n = word.length();
        for (int i = from; i + n <= to; i++) {
            boolean hit = true;
            for (int j = 0; j < n; j++) {
                if (asciiLower(s.charAt(i + j)) != asciiLower(word.charAt(j))) {
                    hit = false;
                    break;
                }
            }
            if (hit) {
                return true;
            }
        }
        return false;
    }

    /**
     * ASCII 转小写（非 ASCII 原样返回）。
     *
     * @param c 字符
     * @return 小写字符
     */
    private static char asciiLower(char c) {
        return (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
    }

    /**
     * 构造方法，创建 AioHttpProxy服务端 实例。
     *
     * @param setting 方法入参 setting
     */
    public AioHttpProxyServer(ServerSetting setting) {
        super(setting);
    }

    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 代理按明文 CONNECT/转发设计，加密请让端点或下游自行处理");
        try {
            int threads = setting.getEventLoops() > 0
                    ? setting.getEventLoops()
                    : Integer.getInteger("aio.http.proxy.threads", Runtime.getRuntime().availableProcessors());
            group = AsynchronousChannelGroup.withFixedThreadPool(threads, r -> {
// 守护/后台线程：有独立生命周期，不适合交给通用执行器
                Thread t = new Thread(r, "aio-httpproxy-iocp");
                t.setDaemon(true);
                return t;
            });
            serverChannel = AsynchronousServerSocketChannel.open(group);
            serverChannel.setOption(StandardSocketOptions.SO_REUSEADDR, setting.isSoReuseAddr());
            serverChannel.bind(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(MIN_BACKLOG));
            setting.setPort(((InetSocketAddress) serverChannel.getLocalAddress()).getPort());
            issueAccept();
            log.info("AIO HttpProxy started on {}:{} (iocpThreads={}, reactive=true)",
                    setting.getHost(), setting.getPort(), threads);
        } catch (Exception e) {
            throw new RuntimeException("AIO HttpProxy 启动失败", e);
        }
    }

    /**
     * issueAccept。
     */
    private void issueAccept() {
        // 不检查 running:start() 模板在 doStart 返回后才置位,否则首挂 accept 永不发生
        if (serverChannel == null || !serverChannel.isOpen()) {
            return;
        }
        serverChannel.accept(null, new CompletionHandler<AsynchronousSocketChannel, Void>() {
            @Override
            public void completed(AsynchronousSocketChannel channel, Void attachment) {
                issueAccept();
                if (!accepting) {
                    // 优雅关闭中：不再接纳新连接（存量连接不受影响）
                    closeQuietly(channel);
                    return;
                }
                if (!tryAcquireConnection()) {
                    // 超限：回 503 + Retry-After 后关闭，拒绝数计入 metrics
                    rejectOverloaded(channel);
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
     * 对超出连接上限的客户端回 503 + {@code Retry-After} 后关闭。
     *
     * @param channel 刚 accept 的连接
     */
    private void rejectOverloaded(AsynchronousSocketChannel channel) {
        if (!setting.isRejectWith503()) {
            closeQuietly(channel);
            return;
        }
        byte[] body = ("Service Unavailable: connection limit reached (maxConnections="
                + setting.getMaxConnections() + ")").getBytes(StandardCharsets.UTF_8);
        byte[] head = ("HTTP/1.1 503 Service Unavailable\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Retry-After: 1\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        ByteBuffer out = ByteBuffer.allocate(head.length + body.length);
        out.put(head).put(body).flip();
        try {
            writeAll(channel, out, () -> closeQuietly(channel), err -> closeQuietly(channel));
        } catch (Throwable t) {
            log.debug("[proxy] 写 503 拒绝响应失败，直接关闭: {}", t.toString());
            closeQuietly(channel);
        }
    }

    /**
     * 处理客户端。
     *
     * @param channel 方法入参 channel
     */
    private void handleClient(AsynchronousSocketChannel channel) {
        try {
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
        } catch (Exception e) {
            log.debug("[proxy] 操作失败，已忽略: {}", e.getMessage());
        }
        // 缓冲区按配置应用（默认不配置时无系统调用）
        applyChannelSocketOptions(channel);
        ClientCtx ctx = new ClientCtx(channel);
        issueClientRead(ctx);
    }

    /**
     * issue客户端读取。
     *
     * @param ctx 上下文，不允许为 null
     */
    private void issueClientRead(ClientCtx ctx) {
        if (!running || ctx.closed) {
            finishClient(ctx);
            return;
        }
        // 管线化：上一轮 read 已把后续请求带回来了，直接解析，不再发起 read。
        // 这条路径省掉一次 read 系统调用与一次完成端口唤醒，是锁步客户端拿不到的收益。
        if (routeFromPending(ctx)) {
            return;
        }
        ctx.clientBuf.clear();
        ctx.client.read(ctx.clientBuf, ctx.clientBuf,
                new CompletionHandler<Integer, ByteBuffer>() {
                    @Override
                    public void completed(Integer n, ByteBuffer buf) {
                        if (n == null || n < 0 || !running) {
                            finishClient(ctx);
                            return;
                        }
                        buf.flip();
                        HeadParser.Result r = ctx.parser.feed(buf);
                        if (r == HeadParser.Result.NEED_MORE) {
                            buf.compact();
                            issueClientRead(ctx);
                            return;
                        }
                        byte[] leftover = new byte[buf.remaining()];
                        buf.get(leftover);
                        route(ctx, ctx.parser.head(), leftover);
                    }

                    @Override
                    public void failed(Throwable exc, ByteBuffer attachment) {
                        finishClient(ctx);
                    }
                });
    }

    /**
     * 尝试用已到达的残留字节解析下一请求（HTTP/1.1 管线化）。
     *
     * @param ctx 上下文，不允许为 null
     * @return true 表示已接管（已路由或已关闭），调用方不得再发起 read
     */
    private boolean routeFromPending(ClientCtx ctx) {
        if (ctx.pendingReqLen <= 0) {
            return false;
        }
        byte[] pending = ctx.pendingReqBytes;
        int len = ctx.pendingReqLen;
        // 先清零：route 内部会按「请求体之后还有没有剩余」重新写入新的残留
        ctx.pendingReqLen = 0;
        ByteBuffer buf = ByteBuffer.wrap(pending, 0, len);
        HeadParser.Result r = ctx.parser.feed(buf);
        if (r == HeadParser.Result.NEED_MORE) {
            // 半包：字节已进解析器累加器，剩下的由正常 read 补齐
            return false;
        }
        if (r == HeadParser.Result.ERROR) {
            finishClient(ctx);
            return true;
        }
        int rest = buf.remaining();
        byte[] leftover = new byte[rest];
        buf.get(leftover);
        route(ctx, ctx.parser.head(), leftover);
        return true;
    }

    /**
     * 追加「尚未解析的客户端请求字节」。
     *
     * @param ctx 上下文，不允许为 null
     * @param src 源数组，不允许为 null
     * @param off 起始偏移
     * @param len 长度
     */
    private void appendPendingRequest(ClientCtx ctx, byte[] src, int off, int len) {
        if (len <= 0) {
            return;
        }
        int have = ctx.pendingReqLen;
        byte[] dst = ctx.pendingReqBytes;
        if (dst == null || dst.length < have + len) {
            dst = new byte[have + len + 256];
            if (have > 0 && ctx.pendingReqBytes != null) {
                System.arraycopy(ctx.pendingReqBytes, 0, dst, 0, have);
            }
            ctx.pendingReqBytes = dst;
        }
        System.arraycopy(src, off, dst, have, len);
        ctx.pendingReqLen = have + len;
    }

    /**
     * 把请求体中继时读超量的字节转入待解析队列。
     *
     * <p>请求体方向原来不传 overflow，管线化客户端随后的请求会被丢弃；
     * 响应体方向早已按粘包处理，这里补齐对称性。</p>
     *
     * @param ctx 上下文，不允许为 null
     */
    private void captureClientOverflow(ClientCtx ctx) {
        ByteBuffer overflow = ctx.clientOverflowBuf;
        if (overflow.position() <= 0) {
            return;
        }
        overflow.flip();
        int n = overflow.remaining();
        int have = ctx.pendingReqLen;
        byte[] dst = ctx.pendingReqBytes;
        if (dst == null || dst.length < have + n) {
            dst = new byte[have + n];
            if (have > 0 && ctx.pendingReqBytes != null) {
                System.arraycopy(ctx.pendingReqBytes, 0, dst, 0, have);
            }
            ctx.pendingReqBytes = dst;
        }
        overflow.get(dst, have, n);
        ctx.pendingReqLen = have + n;
        overflow.clear();
    }

    /**
     * route。
     *
     * @param ctx 上下文，不允许为 null
     * @param head 头部，不允许为 null
     * @param leftover 方法入参 leftover
     */
    private void route(ClientCtx ctx, RequestHead head, byte[] leftover) {
        if ("CONNECT".equalsIgnoreCase(head.method)) {
            tunnel(ctx, head);
        } else {
            forward(ctx, head, leftover);
        }
    }

    /**
     * 无限双向泵(隧道用):任一方向终止即关两端并触发一次 onClose。
     */
    private final class Pump implements CompletionHandler<Integer, Void> {

        /**
         * 源通道
         */
        private final AsynchronousSocketChannel src;
        /**
         * 目标通道
         */
        private final AsynchronousSocketChannel dst;
        /**
         * 中转缓冲(池化)
         */
        private final ByteBuffer buf = acquireRelayBuf();
        /**
         * 共享去重标志
         */
        private final java.util.concurrent.atomic.AtomicBoolean fired;
        /**
         * 关闭回调
         */
        private final Runnable onClose;

        Pump(AsynchronousSocketChannel src, AsynchronousSocketChannel dst,
             java.util.concurrent.atomic.AtomicBoolean fired, Runnable onClose) {
            this.src = src;
            this.dst = dst;
            this.fired = fired;
            this.onClose = onClose;
        }

        /**
         * 启动读取。
         */
        void start() {
            if (!running || !src.isOpen()) {
                finish();
                return;
            }
            buf.clear();
            src.read(buf, null, this);
        }

        @Override
        public void completed(Integer n, Void attachment) {
            if (n == null || n < 0) {
                finish();
                return;
            }
            buf.flip();
            dst.write(buf, null, new CompletionHandler<Integer, Void>() {
                @Override
                public void completed(Integer w, Void attachment) {
                    if (buf.hasRemaining()) {
                        dst.write(buf, null, this);
                        return;
                    }
                    Pump.this.start();
                }

                @Override
                public void failed(Throwable exc, Void attachment) {
                    finish();
                }
            });
        }

        @Override
        public void failed(Throwable exc, Void attachment) {
            finish();
        }

        /**
         * 完成
         * @return 返回值
        */
        private void finish() {
            if (fired.compareAndSet(false, true)) {
                releaseRelayBuf(buf);
                closeQuietly(src);
                closeQuietly(dst);
                onClose.run();
            }
        }
    }
    // ==================== CONNECT 隧道 ====================

    /**
     * CONNECT 隧道:异步连目标 → 回 200 → 双向异步泵。
     * @param ctx 上下文，不允许为 null
     * @param head 头部，不允许为 null
     */
    private void tunnel(ClientCtx ctx, RequestHead head) {
        connectAsync(new InetSocketAddress(head.host, head.port),
                backend -> {
                    writeAll(ctx.client, ByteBuffer.wrap(
                            "HTTP/1.1 200 Connection Established\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII)),
                            () -> {
                                java.util.concurrent.atomic.AtomicBoolean fired =
                                        new java.util.concurrent.atomic.AtomicBoolean(false);
                                Runnable onClose = () -> finishClient(ctx);
                                new Pump(ctx.client, backend, fired, onClose).start();
                                new Pump(backend, ctx.client, fired, onClose).start();
                            },
                            err -> finishClient(ctx));
                },
                err -> respondErrorAndClose(ctx, 502, "Bad Gateway"));
    }

    // ==================== 普通请求转发 ====================

    /**
     * 转发请求到后端。
     * @param ctx 上下文，不允许为 null
     * @param head 头部，不允许为 null
     * @param leftover 方法入参 leftover
     */
    private void forward(ClientCtx ctx, RequestHead head, byte[] leftover) {
        // 同一客户端会话内顺序请求复用同一条后端连接（1:1，不做跨客户端池）。
        // 每请求新建后端连接会把请求速率变成「连接速率」：Windows 上 TIME_WAIT 迅速
        // 占满本地临时端口，实测 128 并发会从预热后的数千 QPS 退化到 13–22 QPS、
        // p50 ≈ 1s（TCP 重传档）。复用后这条连接由 finishClient 统一关闭。
        AsynchronousSocketChannel reused = ctx.backend;
        if (reused != null && reused.isOpen()
                && ObjectUtils.nullSafeEquals(head.host, ctx.backendHost)
                && head.port == ctx.backendPort) {
            sendRequest(ctx, reused, head, leftover);
            return;
        }
        closeQuietly(ctx.backend);
        ctx.backend = null;
        connectAsync(new InetSocketAddress(head.host, head.port),
                backend -> sendRequest(ctx, backend, head, leftover),
                err -> {
                    log.debug("连后端失败: {}", err.getMessage());
                    respondErrorAndClose(ctx, 502, "Bad Gateway");
                });
    }

    /**
     * 发送改写后的请求头与体前缀。
     */
    private void sendRequest(ClientCtx ctx, AsynchronousSocketChannel backend,

                             RequestHead head, byte[] leftover) {
        ctx.backend = backend;
        ctx.backendHost = head.host;
        ctx.backendPort = head.port;
        ctx.lastKeepAlive = head.keepAlive;
        // 直接序列化进 byte[]：旧实现每条头都用 String 拼接 + getBytes 再写进
        // ByteArrayOutputStream，最后还要 toByteArray() 复制一次，单请求固定开销大。
        byte[] buf = ctx.headBuf;
        int cap = 256 + head.headers.size() * 48;
        if (buf == null || buf.length < cap) {
            buf = new byte[cap];
            ctx.headBuf = buf;
        }
        int p = 0;
        p = writeAscii(buf, p, head.method);
        buf[p++] = ' ';
        String origin = head.extractOriginForm();
        p = writeAscii(buf, p, origin);
        p = writeAscii(buf, p, " HTTP/1.1\r\n");
        boolean hasHost = false;
        for (String line : head.headers) {
            if (startsWithAsciiIgnoreCase(line, "host:")) {
                hasHost = true;
                p = writeAscii(buf, p, "Host: ");
                p = writeAscii(buf, p, head.host);
                buf[p++] = ':';
                p = writeIntAscii(buf, p, head.port);
                p = writeCrlf(buf, p);
            } else if (startsWithAsciiIgnoreCase(line, "proxy-")
                    || startsWithAsciiIgnoreCase(line, "connection:")
                    || startsWithAsciiIgnoreCase(line, "content-length:")) {
                // 剥离逐跳头与长度头(长度单独补)
            } else {
                p = writeAscii(buf, p, line);
                p = writeCrlf(buf, p);
            }
        }
        if (!hasHost) {
            p = writeAscii(buf, p, "Host: ");
            p = writeAscii(buf, p, head.host);
            buf[p++] = ':';
            p = writeIntAscii(buf, p, head.port);
            p = writeCrlf(buf, p);
        }
        long bodyLen = Math.max(0, head.contentLength);
        p = writeAscii(buf, p, head.keepAlive ? "Connection: keep-alive\r\n" : "Connection: close\r\n");
        if (bodyLen > 0) {
            p = writeAscii(buf, p, "Content-Length: ");
            p = writeLongAscii(buf, p, bodyLen);
            p = writeCrlf(buf, p);
        }
        buf[p++] = '\r';
        buf[p++] = '\n';

        ByteBuffer out;
        // 每请求必须重新计发送量：上一个请求可能恰好把体发完，直接沿用会把本请求的体判成已发
        ctx.reqBodySent = 0;
        if (ArrayUtils.isNotEmpty(leftover)) {
            int take = (int) Math.min(leftover.length, bodyLen);
            int total = p + take;
            if (total > buf.length) {
                buf = java.util.Arrays.copyOf(buf, total);
                ctx.headBuf = buf;
            }
            System.arraycopy(leftover, 0, buf, p, take);
            ctx.reqBodySent = take;
            out = ByteBuffer.wrap(buf, 0, total);
            // 管线化：请求体之后若还跟着下一请求，必须保留；旧实现随 leftover 一起丢弃
            appendPendingRequest(ctx, leftover, take, leftover.length - take);
        } else {
            out = ByteBuffer.wrap(buf, 0, p);
        }
        ctx.reqBodyLeft = bodyLen - ctx.reqBodySent;
        writeAll(backend, out,
                () -> afterRequestHeadSent(ctx, backend),
                err -> {
                    finishClient(ctx);
                    closeQuietly(backend);
                });
    }

    /**
     * 请求头已发:补齐剩余请求体后进入响应阶段。
     * @param ctx 上下文，不允许为 null
     * @param backend 方法入参 backend
     */
    private void afterRequestHeadSent(ClientCtx ctx, AsynchronousSocketChannel backend) {
        if (ctx.reqBodyLeft > 0) {
            new LimitedRelay(ctx.client, backend, ctx.reqBodyLeft,
                    () -> {
                        captureClientOverflow(ctx);
                        readBackendResponse(ctx, backend);
                    },
                    () -> readBackendResponse(ctx, backend),
                    err -> finishClient(ctx),
                    ctx.clientOverflowBuf).start();
            return;
        }
        readBackendResponse(ctx, backend);
    }

    /**
     * 异步读后端响应头并中继响应体。
     * @param ctx 上下文，不允许为 null
     * @param backend 方法入参 backend
     */
    private void readBackendResponse(ClientCtx ctx, AsynchronousSocketChannel backend) {
        ResponseParser parser = new ResponseParser();
        ByteBuffer bbuf = ctx.backendBuf;
        // 上一请求可能预读了多余字节（粘包）：先喂给 parser，有残留则直接进入响应头解析
        if (bbuf.position() > 0) {
            bbuf.flip();
            HeadParser.Result r = parser.feed(bbuf);
            if (r != HeadParser.Result.NEED_MORE) {
                if (r == HeadParser.Result.DONE) {
                    onResponseHead(ctx, backend, parser.meta(), bbuf);
                } else {
                    finishClient(ctx);
                }
                return;
            }
            bbuf.compact();
        }
        pumpParse(backend, bbuf, parser,
                () -> onResponseHead(ctx, backend, parser.meta(), bbuf),
                () -> finishClient(ctx),
                err -> finishClient(ctx));
    }

    /**
     * 循环解析直至响应头就绪。
     */
    private void pumpParse(AsynchronousSocketChannel ch, ByteBuffer buf,
                           ResponseParser parser, Runnable onDone,
                           Runnable onEof, java.util.function.Consumer<Throwable> onError) {
        // 不清除已有残留：readBackendResponse 可能已 compact 留下未消费字节（粘包），
        // 此时 position>0，read 从当前位置继续写，保留前段数据
        ch.read(buf, buf, new CompletionHandler<Integer, ByteBuffer>() {
            @Override
            public void completed(Integer n, ByteBuffer b) {
                if (n == null || n < 0) {
                    onEof.run();
                    return;
                }
                b.flip();
                HeadParser.Result r = parser.feed(b);
                if (r == HeadParser.Result.NEED_MORE) {
                    b.compact();
                    pumpParse(ch, b, parser, onDone, onEof, onError);
                    return;
                }
                if (r == HeadParser.Result.ERROR) {
                    onError.accept(new java.io.IOException("非法后端响应头"));
                    return;
                }
                onDone.run();
            }

            @Override
            public void failed(Throwable exc, ByteBuffer attachment) {
                onError.accept(exc);
            }
        });
    }

    /**
     * 响应头就绪:回传头与体前缀,限量中继剩余体。
     */
    private void onResponseHead(ClientCtx ctx, AsynchronousSocketChannel backend,
                                ResponseMeta meta, ByteBuffer leftoverBuf) {
        long cl = Math.max(0, meta.contentLength);
        // 仅消费本响应的 body 前缀；若首包还带着后续响应（粘包），剩余字节保留在
        // leftoverBuf 中，由 afterResponse 移交下一请求（position 保留为下次解析起点）
        int available = Math.min(leftoverBuf.remaining(), (int) Math.min(cl, Integer.MAX_VALUE));
        // 直接复用连接级缓冲拼「头部 + 体前缀」，省掉 new bodyPart + concat 两次分配/拷贝。
        byte[] headBytes = meta.rawHeader;
        int total = headBytes.length + available;
        byte[] out = ctx.respHeadBuf;
        if (out == null || out.length < total) {
            out = new byte[total + 256];
            ctx.respHeadBuf = out;
        }
        System.arraycopy(headBytes, 0, out, 0, headBytes.length);
        if (available > 0) {
            leftoverBuf.get(out, headBytes.length, available);
        }
        long remaining = cl - available;
        leftoverBuf.compact();

        writeAll(ctx.client, ByteBuffer.wrap(out, 0, total),
                () -> {
                    if (remaining <= 0) {
                        afterResponse(ctx, backend, meta);
                        return;
                    }
                    new LimitedRelay(backend, ctx.client, remaining,
                            () -> afterResponse(ctx, backend, meta),
                            () -> finishClient(ctx),
                            err -> finishClient(ctx),
                            ctx.backendBuf).start();
                },
                err -> finishClient(ctx));
    }

    /**
     * 响应完成:keep-alive 则重置解析器继续下一请求。
     */
    private void afterResponse(ClientCtx ctx, AsynchronousSocketChannel backend,
                               ResponseMeta meta) {
        if (meta.close || !ctx.lastKeepAlive || !running) {
            closeQuietly(backend);
            ctx.backend = null;
            finishClient(ctx);
            return;
        }
        // keep-alive：后端连接留给同一客户端会话的下一个请求复用（见 forward 注释），
        // 只有客户端断开或响应要求 close 时才关。
        ctx.parser.reset();
        issueClientRead(ctx);
    }

    /**
     * concat。
     *
     * @param a 方法入参 a
     * @param b 方法入参 b
     * @return 结果值
     */
    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
    /**
     * 精确中继 N 字节(src→dst,纯异步回调链)。
     */
    private final class LimitedRelay implements CompletionHandler<Integer, Void> {

        /**
         * 源通道
         */
        private final AsynchronousSocketChannel src;
        /**
         * 目标通道
         */
        private final AsynchronousSocketChannel dst;
        /**
         * 中转缓冲(池化)
         */
        private final ByteBuffer buf = acquireRelayBuf();
        /**
         * 粘包溢出缓冲（可空）：本次 read 超过 left 的多余字节留到此缓冲供后续解析
         */
        private final ByteBuffer overflow;
        /**
         * 完成回调
         */
        private final Runnable onDone;
        /**
         * 对端提前关闭回调
         */
        private final Runnable onEof;
        /**
         * 异常回调
         */
        private final java.util.function.Consumer<Throwable> onError;
        /**
         * 剩余字节数
         */
        private long left;

        /**
         * 创建限量中继。
         *
         * @param src    源
         * @param dst    目标
         * @param n      总字节数
         * @param onDone 完成
         * @param onEof  提前 EOF
         * @param onError 异常
         */
        LimitedRelay(AsynchronousSocketChannel src, AsynchronousSocketChannel dst,
                     long n, Runnable onDone, Runnable onEof,
                     java.util.function.Consumer<Throwable> onError) {
            this(src, dst, n, onDone, onEof, onError, null);
        }

        /**
         * 创建限量中继（带溢出缓冲）。
         *
         * @param src      源
         * @param dst      目标
         * @param n        总字节数
         * @param onDone   完成
         * @param onEof    提前 EOF
         * @param onError  异常
         * @param overflow 粘包溢出缓冲，可为 null
         */
        LimitedRelay(AsynchronousSocketChannel src, AsynchronousSocketChannel dst,
                     long n, Runnable onDone, Runnable onEof,
                     java.util.function.Consumer<Throwable> onError,
                     ByteBuffer overflow) {
            this.src = src;
            this.dst = dst;
            this.left = n;
            this.onDone = onDone;
            this.onEof = onEof;
            this.onError = onError;
            this.overflow = overflow;
        }

        /**
         * 启动中继。
         */
        void start() {
            if (left <= 0 || !running) {
                end(onDone);
                return;
            }
            buf.clear();
            src.read(buf, null, this);
        }

        /**
         * 终态回调：先归还中转缓冲再触发业务回调。
         *
         * @param cb 业务回调
         */
        private void end(Runnable cb) {
            releaseRelayBuf(buf);
            cb.run();
        }

        @Override
        public void completed(Integer nRead, Void attachment) {
            if (nRead == null || nRead < 0) {
                end(onEof);
                return;
            }
            buf.flip();
            int readBytes = buf.remaining();
            int toForward = (int) Math.min(readBytes, left);
            if (readBytes > left && overflow != null) {
                // 粘包：本次 read 带回的字节超过本响应剩余量，多余部分留回后端缓冲
                // 供同一后端连接的下一请求解析（否则响应头丢失 → 下一请求错位断连）
                int extra = (int) (readBytes - left);
                overflow.clear();
                // 只把末尾 extra 字节拷给 overflow（[toForward, readBytes) 区间）
                // 注意保持 write 模式语义：position=extra 即「有残留」，readBackendResponse 以此判断
                buf.position(toForward);
                buf.limit(readBytes);
                overflow.put(buf);
                // 回退：让 buf 只包含需要转发给客户端的 toForward 字节
                buf.position(0).limit(toForward);
            } else {
                buf.position(0).limit(toForward);
            }
            dst.write(buf, null, new CompletionHandler<Integer, Void>() {
                @Override
                public void completed(Integer w, Void attachment) {
                    if (buf.hasRemaining()) {
                        dst.write(buf, null, this);
                        return;
                    }
                    left -= toForward;
                    if (left <= 0) {
                        end(onDone);
                    } else {
                        LimitedRelay.this.start();
                    }
                }

                @Override
                public void failed(Throwable exc, Void attachment) {
                    end(() -> onError.accept(exc));
                }
            });
        }

        @Override
        public void failed(Throwable exc, Void attachment) {
            end(() -> onError.accept(exc));
        }
    }

    // ==================== 客户端上下文与生命周期 ====================

    /**
     * 单客户端连接上下文。
     */
    private static final class ClientCtx {

        /**
         * 客户端通道
         */
        final AsynchronousSocketChannel client;
        /**
         * 客户端读缓冲
         */
        final ByteBuffer clientBuf = ByteBuffer.allocateDirect(32768);
        /**
         * 增量头解析器
         */
        final HeadParser parser = new HeadParser();
        /**
         * 后端通道（按客户端会话 1:1 复用）
         */
        volatile AsynchronousSocketChannel backend;
        /**
         * 后端连接对应的主机（复用前必须比对，正向代理可能换目标）
         */
        String backendHost;
        /**
         * 后端连接对应的端口
         */
        int backendPort = -1;
        /**
         * 已发出的请求体字节数
         */
        long reqBodySent;
        /**
         * 尚待转发的请求体字节数
         */
        long reqBodyLeft;
        /**
         * 最近一次请求的 keep-alive 意图
         */
        boolean lastKeepAlive = true;
        /**
         * 后端响应解析缓冲：连接级复用。
         * 关键：KeepAlive 后端高速响应时一次 read 可能带回多个响应（TCP 粘包），
         * 本请求只消费头+体前缀，剩余字节必须保留给下一请求的解析，否则响应头丢失
         * → 下一请求从 body 中间解析 → ERROR → 断连（高并发下表现为偶发 10s 超时）。
         */
        final ByteBuffer backendBuf = ByteBuffer.allocateDirect(16384);
        /**
         * 请求头序列化缓冲（连接级复用，避免每请求新建 byte[]）。
         */
        byte[] headBuf;
        /**
         * 响应头+体前缀拼装缓冲（连接级复用）。
         */
        byte[] respHeadBuf;
        /**
         * 已到达但尚未解析的客户端字节：HTTP/1.1 管线化，或客户端不等响应就发下一请求。
         *
         * <p>旧实现把「请求体之后的剩余字节」直接丢弃：管线化客户端会丢请求，
         * 表现为连接错位甚至挂死。这里保留下来，在上一响应写完后直接解析，
         * 既修掉丢字节，又省掉一次 read 系统调用与完成端口唤醒（每请求 4 次降到 3 次）。</p>
         */
        byte[] pendingReqBytes;
        /**
         * {@link #pendingReqBytes} 中的有效字节数
         */
        int pendingReqLen;
        /**
         * 请求体中继时读超量的溢出缓冲：后端方向叫粘包，客户端方向就是管线化的下一请求。
         */
        final ByteBuffer clientOverflowBuf = ByteBuffer.allocateDirect(16384);
        /**
         * 关闭标志
         */
        boolean closed;

        /**
         * Client Ctx
         * @param client 参数
         * @return 返回值
        */
        ClientCtx(AsynchronousSocketChannel client) {
            this.client = client;
        }
    }

    /**
     * 结束客户端连接(幂等):关通道并归还连接预算。
     * @param ctx 上下文，不允许为 null
     */
    private void finishClient(ClientCtx ctx) {
        if (ctx.closed) {
            return;
        }
        ctx.closed = true;
        // 释放可能残留的管线化缓冲，避免连接关闭后仍占着 byte[]
        ctx.pendingReqLen = 0;
        ctx.pendingReqBytes = null;
        closeQuietly(ctx.client);
        closeQuietly(ctx.backend);
        releaseConnection();
    }

    /**
     * 回错误并关闭。
     * @param ctx 上下文，不允许为 null
     * @param code 编码，不允许为 null
     * @param reason 方法入参 reason
     */
    private void respondErrorAndClose(ClientCtx ctx, int code, String reason) {
        byte[] resp = ("HTTP/1.1 " + code + " " + reason
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        writeAll(ctx.client, ByteBuffer.wrap(resp),
                () -> finishClient(ctx),
                e -> finishClient(ctx));
    }

    /**
     * 异步建立后端连接。
     */
    private void connectAsync(InetSocketAddress addr,
                              java.util.function.Consumer<AsynchronousSocketChannel> onDone,
                              java.util.function.Consumer<Throwable> onError) {
        AsynchronousSocketChannel ch;
        try {
            ch = AsynchronousSocketChannel.open(group);
            ch.setOption(StandardSocketOptions.TCP_NODELAY, true);
        } catch (Exception e) {
            onError.accept(e);
            return;
        }
        ch.connect(addr, ch, new CompletionHandler<Void, AsynchronousSocketChannel>() {
            @Override
            public void completed(Void result, AsynchronousSocketChannel channel) {
                onDone.accept(channel);
            }

            @Override
            public void failed(Throwable exc, AsynchronousSocketChannel channel) {
                closeQuietly(channel);
                onError.accept(exc);
            }
        });
    }

    /**
     * 异步写尽整个缓冲。
     */
    private void writeAll(AsynchronousSocketChannel ch, ByteBuffer src,
                          Runnable onDone, java.util.function.Consumer<Throwable> onError) {
        ch.write(src, null, new CompletionHandler<Integer, Void>() {
            @Override
            public void completed(Integer n, Void attachment) {
                if (src.hasRemaining()) {
                    ch.write(src, null, this);
                    return;
                }
                onDone.run();
            }

            @Override
            public void failed(Throwable exc, Void attachment) {
                onError.accept(exc);
            }
        });
    }

    /**
     * 静默关闭通道。
     * @param ch 方法入参 ch
     */
    private static void closeQuietly(AsynchronousSocketChannel ch) {
        if (ch != null) {
            try {
                ch.close();
            } catch (Exception e) {
                log.debug("[proxy] 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    // ==================== 增量头解析器 ====================

    /**
     * HTTP 头增量解析器(peek 式消费,头后剩余字节保留在缓冲中作为体前缀)。
     */
    static final class HeadParser {

        /**
         * 解析结果
         */
        enum Result {
            /**
             * 需要更多数据
             */
            NEED_MORE,
            /**
             * 头就绪(head 可用)
             */
            DONE,
            /**
             * 非法报文
             */
            ERROR
        }

        private byte[] acc = new byte[512];
        private int len;
        private int win;
        private RequestHead head;

        /**
         * 喂入一段字节。
         *
         * @param in 输入缓冲
         * @return 结果;DONE 后缓冲剩余即体前缀
         */
        Result feed(ByteBuffer in) {
            while (in.hasRemaining()) {
                int b = in.get() & 0xFF;
                if (len == acc.length) {
                    acc = java.util.Arrays.copyOf(acc, acc.length * 2);
                }
                acc[len++] = (byte) b;
                win = (win << 8) | b;
                if (win == 0x0D0A0D0A) {
                    head = parse(new String(acc, 0, len,
                            StandardCharsets.ISO_8859_1));
                    return head == null ? Result.ERROR : Result.DONE;
                }
                if (len > 65536) {
                    return Result.ERROR;
                }
            }
            return Result.NEED_MORE;
        }

        /**
         * 获取解析出的头。
         *
         * @return 头信息
         */
        RequestHead head() {
            return head;
        }

        /**
         * 重置以复用于同连接下一请求。
         */
        void reset() {
            len = 0;
            win = 0;
            head = null;
        }

        /**
         * 解析请求头。
         *
         * <p>直接在 ISO-8859-1 字符串上单遍扫描：旧实现用
         * {@code raw.split("\r\n")} + 每行 {@code toLowerCase()}，JFR 里
         * {@code String.split} 占代理 CPU 采样的 40.95%、{@code toLowerCase}
         * 占 7.62%——两者都是每请求固定成本。这里改为按行定位后
         * 用 ASCII 大小写不敏感前缀比较，不再分配小写副本。</p>
         *
         * @param raw 头原文（ISO-8859-1）
         * @return 头信息，非法返回 null
         */
        private RequestHead parse(String raw) {
            int len = raw.length();
            int lineEnd = indexOfCrlf(raw, 0, len);
            if (lineEnd < 0) {
                return null;
            }
            // 请求行：METHOD SP TARGET SP VERSION
            int sp1 = raw.indexOf(' ', 0);
            if (sp1 <= 0 || sp1 >= lineEnd) {
                return null;
            }
            int sp2 = raw.indexOf(' ', sp1 + 1);
            if (sp2 <= sp1 || sp2 >= lineEnd) {
                return null;
            }
            String method = raw.substring(0, sp1);
            String target = raw.substring(sp1 + 1, sp2);
            String version = raw.substring(sp2 + 1, lineEnd);

            String host = null;
            int port = 80;
            long cl = 0;
            String connection = "";
            java.util.List<String> headers = Wraps.list();

            int pos = lineEnd + 2;
            while (pos < len) {
                int end = indexOfCrlf(raw, pos, len);
                if (end < 0) {
                    end = len;
                }
                if (end == pos) {
                    // 空行 = 头结束
                    break;
                }
                String h = raw.substring(pos, end);
                headers.add(h);
                // ASCII 大小写不敏感前缀匹配，不再每行 toLowerCase()
                if (startsWithAsciiIgnoreCase(h, "host:")) {
                    String v = h.substring(5).trim();
                    int idx = v.lastIndexOf(':');
                    if (idx > 0 && idx < v.length() - 1) {
                        host = v.substring(0, idx);
                        try {
                            port = Integer.parseInt(v.substring(idx + 1));
                        } catch (NumberFormatException ignored) {
                            port = 80;
                        }
                    } else {
                        host = v;
                    }
                } else if (startsWithAsciiIgnoreCase(h, "content-length:")) {
                    try {
                        cl = Long.parseLong(h.substring(15).trim());
                    } catch (NumberFormatException e) {
                        log.debug("[proxy] 解析长度失败，已忽略: {}", e.getMessage());
                    }
                } else if (startsWithAsciiIgnoreCase(h, "connection:")) {
                    connection = h.substring(11).trim();
                }
                pos = end + 2;
            }

            if (host == null && target.startsWith("http://")) {
                java.net.URI u = java.net.URI.create(target);
                host = u.getHost();
                port = u.getPort() > 0 ? u.getPort() : 80;
            }
            if (host == null) {
                return null;
            }
            boolean ka = "HTTP/1.1".equalsIgnoreCase(version)
                    ? !"close".equalsIgnoreCase(connection)
                    : "keep-alive".equalsIgnoreCase(connection);
            return new RequestHead(method, target, host, port,
                    headers, cl, connection, ka);
        }
    }

    /**
     * 请求头信息。
     */
    static final class RequestHead {
        /**
         * 方法
         */
        final String method;
        /**
         * 原始目标
         */
        final String target;
        /**
         * 目标主机
         */
        final String host;
        /**
         * 目标端口
         */
        final int port;
        /**
         * 头部行
         */
        final java.util.List<String> headers;
        /**
         * 体长度
         */
        final long contentLength;
        /**
         * Connection 值
         */
        final String connection;
        /**
         * 是否保持连接
         */
        final boolean keepAlive;

        RequestHead(String method, String target, String host, int port,
                    java.util.List<String> headers, long contentLength,
                    String connection, boolean keepAlive) {
            this.method = method;
            this.target = target;
            this.host = host;
            this.port = port;
            this.headers = headers;
            this.contentLength = contentLength;
            this.connection = connection;
            this.keepAlive = keepAlive;
        }

        /**
         * 绝对 URI → 源形式路径。
         */
        String extractOriginForm() {
            if (target.startsWith("http://") || target.startsWith("https://")) {
                java.net.URI u = java.net.URI.create(target);
                String p = u.getRawPath();
                return (StringUtils.isEmpty(p) ? "/" : p)
                        + (u.getRawQuery() != null ? "?" + u.getRawQuery() : "");
            }
            return target;
        }
    }

    /**
     * 响应头增量解析器(结构同 HeadParser,提取 CL/Connection)。
     */
    static final class ResponseParser {

        private byte[] acc = new byte[256];
        private int len;
        private int win;
        private ResponseMeta meta;

        /**
         * 喂入后端响应字节。
         *
         * @param in 缓冲
         * @return 结果
         */
        HeadParser.Result feed(ByteBuffer in) {
            while (in.hasRemaining()) {
                int b = in.get() & 0xFF;
                if (len == acc.length) {
                    acc = java.util.Arrays.copyOf(acc, acc.length * 2);
                }
                acc[len++] = (byte) b;
                win = (win << 8) | b;
                if (win == 0x0D0A0D0A) {
                    meta = parse(java.util.Arrays.copyOf(acc, len));
                    return meta == null ? HeadParser.Result.ERROR : HeadParser.Result.DONE;
                }
                if (len > 65536) {
                    return HeadParser.Result.ERROR;
                }
            }
            return HeadParser.Result.NEED_MORE;
        }

        /**
         * 获取响应元数据。
         *
         * @return 元数据
         */
        ResponseMeta meta() {
            return meta;
        }

        /**
         * 解析响应头。
         *
         * <p>与请求侧同口径：不再 {@code text.split("\r\n")} + 逐行
         * {@code toLowerCase()}，改为单遍扫描的 ASCII 前缀比较。</p>
         *
         * @param raw 头原文
         * @return 元数据，非法返回 null
         */
        private ResponseMeta parse(byte[] raw) {
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            int len = text.length();
            if (!text.startsWith("HTTP/")) {
                return null;
            }
            long cl = -1;
            boolean close = false;
            int lineEnd = indexOfCrlf(text, 0, len);
            int pos = lineEnd < 0 ? len : lineEnd + 2;
            while (pos < len) {
                int end = indexOfCrlf(text, pos, len);
                if (end < 0) {
                    end = len;
                }
                if (end == pos) {
                    break;
                }
                if (startsWithAsciiIgnoreCase(text, pos, end, "content-length:")) {
                    try {
                        cl = Long.parseLong(text.substring(pos + 15, end).trim());
                    } catch (NumberFormatException e) {
                        log.debug("[proxy] 解析长度失败，已忽略: {}", e.getMessage());
                    }
                } else if (startsWithAsciiIgnoreCase(text, pos, end, "connection:")
                        && containsAsciiIgnoreCase(text, pos, end, "close")) {
                    close = true;
                }
                pos = end + 2;
            }
            return new ResponseMeta(raw, cl, close);
        }
    }

    /**
     * 响应元数据。
     */
    static final class ResponseMeta {
        /**
         * 原始头(含结尾空行)
         */
        final byte[] rawHeader;
        /**
         * 体长度,-1 表示未声明
         */
        final long contentLength;
        /**
         * 后端是否声明 close
         */
        final boolean close;

        /**
         * Response Meta
         * @param close 关闭
         * @param contentLength 长整数
         * @param rawHeader 参数
         * @return 返回值
        */
        ResponseMeta(byte[] rawHeader, long contentLength, boolean close) {
            this.rawHeader = rawHeader;
            this.contentLength = contentLength;
            this.close = close;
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
                log.debug("[proxy] 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        if (group != null) {
            try {
                group.shutdownNow();
            } catch (Exception e) {
                log.debug("[proxy] 操作失败，已忽略: {}", e.getMessage());
            }
        }
        log.info("AIO HttpProxy stopped");
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }

    /**
     * 获取活跃连接数。
     *
     * @return 活跃连接数
     */
    @Override
    public int getActiveConnections() {
        return metrics.getActiveConnections();
    }

}