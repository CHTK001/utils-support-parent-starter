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
     * 中转缓冲池上限,超出后交由 GC 释放原生内存。
     */
    private static final int RELAY_BUF_POOL_MAX = 64;

    /**
     * 16K 直接中转缓冲池(Pump/LimitedRelay 复用,避免每连接原生内存分配)。
     */
    private static final RelayBufferPool RELAY_BUFS =
            new RelayBufferPool(16384, RELAY_BUF_POOL_MAX);

    /**
     * 一次后端写最多打包的请求数（向后端管线化发送的批量上限）。
     */
    private static final int MAX_BATCH_REQS = 16;

    /**
     * 一次后端写最多打包的字节数（防止单写过大阻塞 IOCP 线程过久）。
     */
    private static final int MAX_BATCH_BYTES = 1 << 20;

    /**
     * 单个请求声明体的上限（Content-Length 由客户端声明，必须设限）。
     *
     * <p>{@code sendQueued} 的扩容条件是 {@code need = 256 + headers*48 + bodyLen}，
     * 不设限时客户端声明 {@code Content-Length: 2000000000} 且只发 1 字节，
     * 就会触发一次 2 GB 的 {@code Arrays.copyOf} —— 单连接即可 OOM。</p>
     */
    private static final long MAX_DECLARED_BODY = 256L << 20;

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
        return RELAY_BUFS.acquire();
    }

    /**
     * 归还 16K 直接缓冲(仅空闲时调用;池满则丢弃交由 GC 释放)。
     *
     * @param buf 待归还缓冲
     */
    private static void releaseRelayBuf(ByteBuffer buf) {
        RELAY_BUFS.release(buf);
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
     * issue客户端读取（始终保持一条未完成 read，把「响应写回前预读下一请求」做实）。
     *
     * <p>结构升级：与锁步「读一条→发一条→等一条响应」不同，客户端读一次可带回
     * K 条请求，全部解析入队后由 {@link #pumpQueue} 批量序列化进一次后端写；
     * 响应严格按请求顺序中继。K 条请求只付一次 read 唤醒 + 一次后端写唤醒。</p>
     *
     * @param ctx 上下文，不允许为 null
     */
    private void issueClientRead(ClientCtx ctx) {
        if (!running || ctx.closed || ctx.tunneling) {
            if (ctx.tunneling) {
                return;
            }
            finishClient(ctx);
            return;
        }
        // 半包请求体的 LimitedRelay 正在从客户端补齐剩余体：此时挂客户端读会把
        // 体尾字节当新请求解析，等中继完成再恢复预读
        if (ctx.partialRelay || ctx.readIssued) {
            return;
        }
        ctx.readIssued = true;
        CompletionHandler<Integer, ByteBuffer> handler = new CompletionHandler<Integer, ByteBuffer>() {
            @Override
            public void completed(Integer n, ByteBuffer buf) {
                if (n == null || n < 0 || !running) {
                    ctx.readIssued = false;
                    finishClient(ctx);
                    return;
                }
                buf.flip();
                int r = parseBuffer(ctx, buf);
                pumpQueue(ctx);
                if (r == 2) {
                    ctx.partialRelay = true;
                }
                ctx.readIssued = false;
                if (r == 0) {
                    issueClientRead(ctx);
                    return;
                }
                if (r == 1) {
                    issueClientRead(ctx);
                }
            }

            @Override
            public void failed(Throwable exc, ByteBuffer attachment) {
                ctx.readIssued = false;
                finishClient(ctx);
            }
        };
        // 解析器(HeadParser)自己累积半包头，clientBuf 每次读前清空即可：
        // 保留已消费字节会导致下一段数据追加在旧字节之后被重复解析（请求被复制多份）
        ctx.clientBuf.clear();
        ctx.client.read(ctx.clientBuf, ctx.clientBuf, handler);
    }

    /**
     * 解析缓冲里的完整请求并入队（可含多条，管线化）。
     *
     * @param ctx 上下文，不允许为 null
     * @param buf 已 flip 的读缓冲，不允许为 null
     * @return 0=头半包需继续 read；1=全部完整解析；2=请求体未收齐（调用方应 pumpQueue 而非 issueClientRead）
     */
    private int parseBuffer(ClientCtx ctx, ByteBuffer buf) {
        while (buf.hasRemaining()) {
            HeadParser.Result r = ctx.parser.feed(buf);
            if (r == HeadParser.Result.NEED_MORE) {
                buf.compact();
                return 0;
            }
            if (r == HeadParser.Result.ERROR) {
                // 头过大或格式非法：明确回 431，避免静默断连让调用方误判为网络故障
                respondErrorAndClose(ctx, 431, "Request Header Fields Too Large");
                return 0;
            }
            RequestHead head = ctx.parser.head();
            ctx.parser.reset();
            if ("CONNECT".equalsIgnoreCase(head.method)) {
                // 隧道不走请求队列：立即建双向泵，整条连接交给 Pump
                ctx.tunneling = true;
                tunnel(ctx, head);
                return 1;
            }
            if (head.chunked) {
                // v1 不支持 chunked 请求体。绝不能「剥掉 Content-Length + 透传
                // Transfer-Encoding」把请求交给后端——后端会按 chunked 一直等体，
                // 把后续请求字节当成 chunk 解析（CL.TE 请求走私）。
                log.debug("[proxy] 拒绝带 Transfer-Encoding 的请求（v1 不支持 chunked 体）");
                respondErrorAndClose(ctx, 400, "Bad Request: chunked body unsupported");
                return 0;
            }
            long bodyLen = Math.max(0, head.contentLength);
            if (bodyLen > MAX_DECLARED_BODY) {
                // Content-Length 是客户端可任意声明的：不设上限时 sendQueued 会按它
                // 扩容缓冲（need = ... + bodyLen），单连接即可耗尽堆。超限直接 413。
                log.debug("[proxy] 拒绝声明体长 {} 的请求（上限 {}）", bodyLen, MAX_DECLARED_BODY);
                respondErrorAndClose(ctx, 413, "Payload Too Large");
                return 0;
            }
            int avail = buf.remaining();
            int take = (int) Math.min(avail, bodyLen);
            byte[] body = new byte[take];
            // 批量取（等价 System.arraycopy，对直接缓冲是 intrinsic）；
            // 旧实现逐字节 buf.get()，1 KiB 体就是 1024 次边界检查 + 方法调用。
            if (take > 0) {
                buf.get(body, 0, take);
            }
            boolean complete = take >= bodyLen;
            ctx.reqQueue.add(new ReqEntry(head, body, take, complete));
            if (!complete) {
                // 体未收齐：剩余字节还没到（take 已取走缓冲全部剩余），
                // 返回 2 让调用方 pumpQueue 单独成批，由 afterPartialHeadSent
                // 用 LimitedRelay 从客户端补齐剩余体
                return 2;
            }
            if (!buf.hasRemaining()) {
                return 1;
            }
        }
        return 1;
    }

    /**
     * 解析溢出缓冲里的下一请求（请求体中继时读超量捕获的字节）。
     *
     * @param ctx 上下文，不允许为 null
     * @param overflow 已 flip 的溢出缓冲，不允许为 null
     */
    private void drainPending(ClientCtx ctx, ByteBuffer overflow) {
        if (overflow.remaining() <= 0) {
            return;
        }
        int r = parseBuffer(ctx, overflow);
        if (r == 0) {
            issueClientRead(ctx);
            return;
        }
        pumpQueue(ctx);
        if (r == 1) {
            issueClientRead(ctx);
        }
    }

    /**
     * 把请求体中继时读超量的字节直接解析并入队（管线化下一请求）。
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
        drainPending(ctx, overflow);
    }

    /**
     * 发送器：把队列里的请求批量序列化进一次后端写（向后端管线化发送）。
     *
     * <p>同一客户端会话内顺序请求复用同一条后端连接（1:1，不做跨客户端池）：
     * 每请求新建后端连接会把请求速率变成「连接速率」，Windows 上 TIME_WAIT
     * 迅速占满本地临时端口，实测 128 并发会从预热后的数千 QPS 退化到 13–22 QPS。</p>
     *
     * <p>响应严格按请求顺序中继：队列里「体未收齐」的请求必须单独成批——它的剩余体
     * 要从客户端继续读，若与后续请求拼进同一次写，后端会把后续请求的字节当成它的
     * 体，造成整条连接错位。</p>
     *
     * @param ctx 上下文，不允许为 null
     */
    private void pumpQueue(ClientCtx ctx) {
        // 检查与置位必须原子：afterResponse 与 sendCallback 可在不同完成线程同时到达，
        // 非原子会让两侧都通过守卫、双双 sendQueued，把同一批请求发两遍 → 后端双份响应。
        synchronized (ctx) {
            if (ctx.sending || ctx.tunneling || ctx.partialRelay
                    || ctx.reqQueue.isEmpty() || !running || ctx.closed) {
                return;
            }
            ctx.sending = true;
        }
        ReqEntry first = ctx.reqQueue.peek();
        AsynchronousSocketChannel backend = ctx.backend;
        if (backend == null || !backend.isOpen()
                || !ObjectUtils.nullSafeEquals(first.head.host, ctx.backendHost)
                || first.head.port != ctx.backendPort) {
            // 首条请求决定后端地址：换目标时必须先关旧后端，否则旧通道读取回调仍在途
            if (backend != null && backend.isOpen()) {
                closeQuietly(backend);
            }
            // 建连成功后由 sendQueued 继续排空队列
            ctx.sending = true;
            connectAsync(new InetSocketAddress(first.head.host, first.head.port),
                    ch -> {
                        ctx.backend = ch;
                        ctx.backendHost = first.head.host;
                        ctx.backendPort = first.head.port;
                        // 响应方向交给直通泵：不解析响应，后端读到什么就发给客户端什么
                        RespPump pump = new RespPump(ctx, ch);
                        ctx.respPump = pump;
                        pump.start();
                        sendQueued(ctx);
                    },
                    err -> {
                        ctx.sending = false;
                        log.debug("连后端失败: {}", err.getMessage());
                        respondErrorAndClose(ctx, 502, "Bad Gateway");
                    });
            return;
        }
        ctx.sending = true;
        sendQueued(ctx);
    }

    /**
     * 把队列头部的一批请求序列化进一次后端写。
     *
     * @param ctx 上下文，不允许为 null
     */
    private void sendQueued(ClientCtx ctx) {
        if (ctx.reqQueue.isEmpty() || !running || ctx.closed) {
            ctx.sending = false;
            return;
        }
        // 半包请求体单独成批：不与完整请求混在同一批，避免对同一后端通道并发 writeAll
        ReqEntry first = ctx.reqQueue.peek();
        if (first == null) {
            ctx.sending = false;
            return;
        }
        if (!first.complete) {
            ctx.reqQueue.poll();
            ctx.inFlight.incrementAndGet();
            ctx.lastKeepAlive = first.head.keepAlive;
            byte[] pbuf = ctx.sendBuf;
            if (pbuf == null) {
                pbuf = new byte[MAX_BATCH_BYTES + 512];
                ctx.sendBuf = pbuf;
            }
            int plen = 0;
            int need = 256 + first.head.headers.size() * 48 + first.bodyLen;
            if (pbuf.length < need) {
                pbuf = java.util.Arrays.copyOf(pbuf, Math.max(need, pbuf.length * 2));
                ctx.sendBuf = pbuf;
            }
            plen = serializeHead(pbuf, plen, first.head);
            System.arraycopy(first.body, 0, pbuf, plen, first.bodyLen);
            plen += first.bodyLen;
            final long partialContentLength = first.head.contentLength;
            final int partialBodySent = first.bodyLen;
            writeAll(ctx.backend, ByteBuffer.wrap(pbuf, 0, plen),
                    () -> {
                        ctx.sending = false;
                        afterPartialHeadSent(ctx, ctx.backend,
                                partialContentLength, partialBodySent);
                    },
                    err -> {
                        ctx.sending = false;
                        finishClient(ctx);
                        closeQuietly(ctx.backend);
                    });
            return;
        }
        byte[] buf = ctx.sendBuf;
        if (buf == null) {
            buf = new byte[MAX_BATCH_BYTES + 512];
            ctx.sendBuf = buf;
        }
        int len = 0;
        int count = 0;
        while (count < MAX_BATCH_REQS) {
            ReqEntry e = ctx.reqQueue.peek();
            if (e == null || !e.complete) {
                break;
            }
            int need = 256 + e.head.headers.size() * 48 + e.bodyLen;
            if (len + (long) need > MAX_BATCH_BYTES && count > 0) {
                // 单批超过上限：本批先发出去，避免多请求叠加无限扩容
                break;
            }
            if (buf.length < len + need) {
                buf = java.util.Arrays.copyOf(buf, Math.max(len + need, buf.length * 2));
                ctx.sendBuf = buf;
            }
            len = serializeHead(buf, len, e.head);
            System.arraycopy(e.body, 0, buf, len, e.bodyLen);
            len += e.bodyLen;
            ctx.reqQueue.poll();
            ctx.inFlight.incrementAndGet();
            ctx.lastKeepAlive = e.head.keepAlive;
            count++;
        }
        if (len > 0) {
            writeAll(ctx.backend, ByteBuffer.wrap(buf, 0, len),
                    () -> {
                        ctx.sending = false;
                        pumpQueue(ctx);
                        // 严格定序：仅当没有任何响应在途（读头或体中继）时才发起读；
                        // 其余响应由 afterResponse 在前一条完整中继后发起，避免与在途回写交错
                        if (!ctx.readingResponse && !ctx.relaying) {
                            readBackendResponse(ctx, ctx.backend);
                        }
                    },
                    err -> {
                        ctx.sending = false;
                        finishClient(ctx);
                        closeQuietly(ctx.backend);
                    });
        } else {
            ctx.sending = false;
        }
    }

    /**
     * 序列化请求头到字节数组（剥离逐跳头与长度头，Host 归一化为 host:port）。
     *
     * @param buf 目标数组，不允许为 null
     * @param p   写入位置
     * @param head 请求头，不允许为 null
     * @return 写入后的位置
     */
    private int serializeHead(byte[] buf, int p, RequestHead head) {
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
        return p;
    }

    /**
     * 体不全请求的头已发：从客户端补齐剩余体后进入响应阶段。
     * @param ctx 上下文，不允许为 null
     * @param backend 后端通道，不允许为 null
     * @param bodyLen 请求体总长
     * @param sent 已随头发出的体前缀字节数
     */
    private void afterPartialHeadSent(ClientCtx ctx, AsynchronousSocketChannel backend,
                                      long bodyLen, int sent) {
        long left = bodyLen - sent;
        if (left > 0) {
            // 中继期间挂起客户端预读，避免体尾字节被当新请求解析
            ctx.partialRelay = true;
            new LimitedRelay(ctx.client, backend, left,
                    () -> {
                        ctx.partialRelay = false;
                        captureClientOverflow(ctx);
                        issueClientRead(ctx);
                    },
                    () -> {
                        ctx.partialRelay = false;
                        issueClientRead(ctx);
                    },
                    err -> finishClient(ctx),
                    ctx.clientOverflowBuf).start();
            return;
        }
        ctx.partialRelay = false;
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
    // ==================== 响应直通泵 ====================

    /**
     * 响应方向直通泵：后端读 → 客户端写，<b>不解析报文</b>。
     *
     * <p>HTTP 是透明代理，同一连接的响应严格按后端发送顺序回给客户端，代理不需要知道
     * 一条响应在哪里结束。旧实现（解析响应头 + 按 `Content-Length` 限量中继）每条响应
     * 要额外付「解析 + 一次独立写」的回调，且 6 个并发缺陷全出在那套状态机里；这里
     * 只保留「读到就写、写完再读」的最小回路。</p>
     *
     * <p>换后端（同连接换 Host）或 CONNECT 隧道接管时必须先 {@link #stop()}：旧泵的
     * 在途回调看到 stopped 只释放缓冲，不会去关闭已被新方向接管的客户端通道。</p>
     */
    private final class RespPump implements CompletionHandler<Integer, Void> {

        /**
         * 所属连接
         */
        private final ClientCtx ctx;
        /**
         * 后端通道
         */
        private final AsynchronousSocketChannel backend;
        /**
         * 中转缓冲（池化）
         */
        private final ByteBuffer buf = acquireRelayBuf();
        /**
         * 缓冲已归还
         */
        private final java.util.concurrent.atomic.AtomicBoolean released =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        /**
         * 已被接管（换后端 / 隧道）
         */
        private volatile boolean stopped;

        RespPump(ClientCtx ctx, AsynchronousSocketChannel backend) {
            this.ctx = ctx;
            this.backend = backend;
        }

        /**
         * 启动/续读。
         */
        void start() {
            if (stopped || ctx.closed || !running || !backend.isOpen() || !ctx.client.isOpen()) {
                releaseOnly();
                return;
            }
            buf.clear();
            backend.read(buf, null, this);
        }

        /**
         * 停止（不关客户端；由接管方继续）。
         */
        void stop() {
            stopped = true;
        }

        @Override
        public void completed(Integer n, Void attachment) {
            if (stopped) {
                releaseOnly();
                return;
            }
            if (n == null || n < 0) {
                finish();
                return;
            }
            buf.flip();
            ctx.client.write(buf, null, new CompletionHandler<Integer, Void>() {
                @Override
                public void completed(Integer w, Void attachment) {
                    if (stopped) {
                        releaseOnly();
                        return;
                    }
                    if (buf.hasRemaining()) {
                        ctx.client.write(buf, null, this);
                        return;
                    }
                    start();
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
         * 结束：归还缓冲并收尾整条连接（被接管时只归还缓冲）。
         */
        private void finish() {
            releaseOnly();
            if (!stopped) {
                finishClient(ctx);
            }
        }

        /**
         * 只归还缓冲（幂等）。
         */
        private void releaseOnly() {
            if (released.compareAndSet(false, true)) {
                releaseRelayBuf(buf);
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
        // 隧道接管整条连接：先停响应直通泵，再丢弃 HTTP 后端连接
        RespPump oldPump = ctx.respPump;
        if (oldPump != null) {
            oldPump.stop();
            ctx.respPump = null;
        }
        closeQuietly(ctx.backend);
        ctx.backend = null;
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

    // ==================== 响应中继 ====================

    /**
     * 异步读后端响应头并中继响应体。
     * @param ctx 上下文，不允许为 null
     * @param backend 方法入参 backend
     */
    private void readBackendResponse(ClientCtx ctx, AsynchronousSocketChannel backend) {
        // 回写响应体期间(relaying=true)同样禁止起读者：onResponseHead 一进入就把
        // readingResponse 置 false，仅看它会让「另一批写完成回调」在体回写窗口里
        // 再起一个后端读者，两读者并发解析同一缓冲 → 响应头重复中继 → body mismatch。
        // 回写期间必有 afterResponse 在 relaying=false 后按 inFlight>0 收尾重启读，不会饿死。
        // 检查与置位必须原子：否则两个事件循环线程在任一方置位前都读到 false，
        // 双双起读者 → 同一响应头被中继两次 → 客户端读到错位流（实测尾窗双 start）。
        boolean start;
        synchronized (ctx) {
            start = !ctx.readingResponse && !ctx.relaying;
            if (start) {
                ctx.readingResponse = true;
            }
        }
        if (!start) {
            return;
        }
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
        // 先置 relaying=true 再清 readingResponse=false：若顺序相反，两行之间存在窗口，
        // 另一个事件循环线程在窗口内读到 readingResponse=false 且 relaying=false，
        // 会绕过 readBackendResponse 的守卫再起一个后端读者（与 readBackendResponse
        // 的检查-置位竞态同源）。两个标志的置位必须在同一把 ctx 锁内完成。
        synchronized (ctx) {
            ctx.relaying = true;
            ctx.readingResponse = false;
        }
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
     * 响应完成:keep-alive 则继续下一请求。
     */
    private void afterResponse(ClientCtx ctx, AsynchronousSocketChannel backend,
                               ResponseMeta meta) {
        synchronized (ctx) {
            ctx.relaying = false;
        }
        ctx.inFlight.decrementAndGet();
        if (meta.close || !ctx.lastKeepAlive || !running) {
            closeQuietly(backend);
            ctx.backend = null;
            finishClient(ctx);
            return;
        }
        // 不要 reset 请求头解析器：客户端管线化时下一请求的半包头可能已累积在
        // HeadParser.acc 中（clientBuf 已 compact 为空），此处 reset 会把它抹掉，
        // 后续 read 拿到的是头中段字节 → 解析 ERROR → 断连（高并发偶发 EOF）。
        // 请求解析器的唯一重置点是 parseBuffer 取走完整头之后。
        // 后端还有在途响应：粘包字节 + 下一个响应继续读（响应写回前预读下一请求）
        boolean needRead = ctx.inFlight.get() > 0;
        pumpQueue(ctx);
        if (needRead) {
            readBackendResponse(ctx, backend);
        }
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
                // 注意：overflow(ctx.backendBuf) 可能已从 onResponseHead 的 compact()
                // 持有下一响应的前段字节，这里必须追加而非 clear，否则下一响应数据丢失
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
        final java.util.concurrent.ConcurrentLinkedDeque<ReqEntry> reqQueue =
                new java.util.concurrent.ConcurrentLinkedDeque<>();
        volatile boolean sending;
        volatile boolean readIssued;
        volatile boolean tunneling;
        volatile boolean partialRelay;
        volatile boolean relaying;
        final java.util.concurrent.atomic.AtomicInteger inFlight =
                new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean readingResponse;
        byte[] sendBuf;
        volatile boolean lastKeepAlive = true;
        /**
         * 后端响应解析缓冲：连接级复用。
         * 关键：KeepAlive 后端高速响应时一次 read 可能带回多个响应（TCP 粘包），
         * 本请求只消费头+体前缀，剩余字节必须保留给下一请求的解析，否则响应头丢失
         * → 下一请求从 body 中间解析 → ERROR → 断连（高并发下表现为偶发 10s 超时）。
         */
        final ByteBuffer backendBuf = ByteBuffer.allocateDirect(16384);
        /**
         * 响应头+体前缀拼装缓冲（连接级复用）。
         */
        byte[] respHeadBuf;
        /**
         * 请求体中继时读超量的溢出缓冲：后端方向叫粘包，客户端方向就是管线化的下一请求。
         */
        final ByteBuffer clientOverflowBuf = ByteBuffer.allocateDirect(16384);
        /**
         * 关闭标志
         */
        boolean closed;
        /**
         * 响应方向直通泵（每个后端连接一个；换目标/改隧道时先 stop 再换）
         */
        volatile RespPump respPump;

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
        // 释放可能残留的请求队列，避免连接关闭后仍占着 byte[]
        ctx.reqQueue.clear();
        closeQuietly(ctx.client);
        closeQuietly(ctx.backend);
        releaseConnection();
    }

    /**
     * 队列条目：已解析、待发送的请求（数据载体）。
     *
     * @param head    请求头，不允许为 null
     * @param body    请求体字节（可能只是前缀），不允许为 null
     * @param bodyLen body 中有效字节数
     * @param complete 体是否已收齐（未收齐须单独成批，剩余体由 LimitedRelay 补齐）
     */
    private record ReqEntry(RequestHead head, byte[] body, int bodyLen, boolean complete) {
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
            boolean te = false;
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
                } else if (startsWithAsciiIgnoreCase(h, "transfer-encoding:")) {
                    // v1 不支持 chunked 体：标记出来，调用方必须拒绝而不是透传（请求走私防护）
                    te = true;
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
                    headers, cl, connection, ka, te);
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
        /**
         * 是否声明了 Transfer-Encoding（v1 不支持 chunked 体，必须拒绝而非透传）。
         *
         * <p>透传的危害：{@code serializeHead} 会剥掉 Content-Length 却保留
         * {@code Transfer-Encoding: chunked}，后端按 chunked 读体，而代理按
         * {@code contentLength}(-1/0) 认为请求已结束——后续请求的字节被后端当成
         * chunk 体解析，即 CL.TE 请求走私。</p>
         */
        final boolean chunked;

        RequestHead(String method, String target, String host, int port,
                    java.util.List<String> headers, long contentLength,
                    String connection, boolean keepAlive) {
            this(method, target, host, port, headers, contentLength, connection, keepAlive, false);
        }

        RequestHead(String method, String target, String host, int port,
                    java.util.List<String> headers, long contentLength,
                    String connection, boolean keepAlive, boolean chunked) {
            this.method = method;
            this.target = target;
            this.host = host;
            this.port = port;
            this.headers = headers;
            this.contentLength = contentLength;
            this.connection = connection;
            this.keepAlive = keepAlive;
            this.chunked = chunked;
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