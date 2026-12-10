package com.chua.common.support.network.server.proxy;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * JDK HTTP 反向代理服务器（基于 {@link AbstractProxyServer} 骨架，短连接）。
 *
 * <p>复用 AbstractProxyServer 的非阻塞批量 accept + 连接限流 + 虚拟线程池；
 * {@link #handleConnection(Socket)} 内完成"读 HTTP 请求 → 解析后端 → 转发 → 回传响应 → 关闭"，
 * 一请求一响应一断。</p>
 *
 * <p>与 vertx 版 {@code VertxHttpProxyServer}（事件循环异步）对等，本实现为 JDK 阻塞版。</p>
 *
 * <p>热路径口径（2026-11-23 优化）：请求/响应头全程字节级扫描，不落地中间 String、
 * 不做 {@code split} 分配；{@code readHeader} 用线程内可增长缓冲替代逐字节同步的
 * {@code ByteArrayOutputStream}；响应体泵送缓冲线程内复用；DEBUG 日志按需求值。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"http-proxy"})
public class HttpProxyServer extends AbstractProxyServer {

    protected final ProxyTargetResolver<InetSocketAddress> targetResolver;
    protected final int connectTimeoutMs;
    protected final int readTimeoutMs;

    /**
     * 后端连接池：复用 keep-alive 后端连接，消除每次请求新建 TCP 连接开销（Reactor+虚拟线程下的吞吐瓶颈）
     */
    private final java.util.Queue<Socket> backendPool = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * 后端连接的输入流缓冲缓存（Socket → BufferedInputStream）。
     *
     * <p>响应头逐字节读，必须走缓冲；同时必须按 Socket 复用同一个实例，
     * 否则每请求新建会把多读的字节吞掉，keep-alive 复用即错位。</p>
     */
    private final java.util.Map<Socket, java.io.InputStream> backendStreams =
            new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * 连接池容量上限
     */
    private static final int BACKEND_POOL_MAX = 8;

    /**
     * 单个请求声明体的上限（Content-Length 由客户端声明，必须设限）。
     */
    private static final int MAX_DECLARED_BODY = 256 << 20;

    /**
     * 单个请求/响应头的大小上限（64 KB）。
     *
     * <p>与 {@code AioHttpProxyServer.HeadParser} 的 64 KB 上限保持一致：低于真实大
     * Cookie 场景会被误拒，高于此值等于每连接可被占用的缓冲。原为 1 MB，
     * 每连接理论峰值占用过高且与另外两个实现口径不一致。</p>
     */
    private static final int MAX_HEADER_SIZE = 65536;

    /**
     * readHeader 的 mark 上限：必须小于 BufferedInputStream 的缓冲（8192），
     * 否则 mark 后一旦 fill() 冲刷缓冲，reset() 会抛 "Resetting to invalid mark"。
     * 8 KiB 已远超正常 HTTP 头（典型 200~800 字节）。
     */
    private static final int HEADER_MARK_LIMIT = 8192 - 512;

    /**
     * 空请求体共享实例：GET/HEAD 等无 body 请求避免每次分配。
     */
    private static final byte[] EMPTY_BODY = new byte[0];

    /**
     * 头名常量（ASCII 小写字节），供字节级扫描做忽略大小写前缀匹配，避免中间 String。
     */
    private static final byte[] H_CONTENT_LENGTH = ascii("content-length:");
    private static final byte[] H_CONNECTION = ascii("connection:");
    private static final byte[] H_TRANSFER_ENCODING = ascii("transfer-encoding:");

    /**
     * 请求头解析用线程内缓冲（初始 1KB，按需倍增，上限 {@link #MAX_HEADER_SIZE}）。
     * <p>虚拟线程一连接一线程，缓冲随连接生命周期复用。</p>
     */
    private static final ThreadLocal<byte[]> HEADER_BUF = ThreadLocal.withInitial(() -> new byte[1024]);

    /**
     * 响应体泵送缓冲（8KB，线程内复用；一连接一线程，无竞争）。
     */
    private static final ThreadLocal<byte[]> PIPE_BUF = ThreadLocal.withInitial(() -> new byte[8192]);

    /**
     * 构造方法，创建 HttpProxy服务端 实例。
     *
     * @param setting 方法入参 setting
     */
    public HttpProxyServer(ServerSetting setting) {
        super(setting);
        initProxy();
        this.targetResolver = remote -> null;
        this.connectTimeoutMs = setting.getReadTimeout();
        this.readTimeoutMs = setting.getWriteTimeout();
    }

    /**
     * 构造方法，创建 HttpProxy服务端 实例。
     *
     * @param setting 方法入参 setting
     * @param targetResolver 目标Resolver，不允许为 null
     */
    public HttpProxyServer(ServerSetting setting, ProxyTargetResolver<InetSocketAddress> targetResolver) {
        super(setting);
        initProxy();
        this.targetResolver = targetResolver;
        this.connectTimeoutMs = setting.getReadTimeout();
        this.readTimeoutMs = setting.getWriteTimeout();
    }

    /**
     * 构造方法，创建 HttpProxy服务端 实例。
     *
     * @param setting 方法入参 setting
     * @param backend 方法入参 backend
     */
    public HttpProxyServer(ServerSetting setting, InetSocketAddress backend) {
        this(setting, remote -> backend);
        log.debug("HttpProxyServer created, preferNonBlockingAccept={}", preferNonBlockingAccept);
    }

    /**
     * 初始化Proxy。
     */
    private void initProxy() {
        this.preferNonBlockingAccept = false;
    }

    @Override
    public com.chua.common.support.network.ProtocolType getProtocolType() {
        return com.chua.common.support.network.ProtocolType.HTTP;
    }

    /**
     * 借出后端连接：优先复用池中空闲连接，无则新建。
     * @param backend 方法入参 backend
     * @return Socket 对象
     * @throws IOException 异常
    */
    private Socket borrowBackend(InetSocketAddress backend) throws IOException {
        Socket pooled;
        while ((pooled = backendPool.poll()) != null) {
            if (pooled.isClosed() || pooled.isInputShutdown() || pooled.isOutputShutdown()) {
                try {
                    pooled.close();
                } catch (IOException e) {
                    log.debug("[proxy] IO 操作失败，已忽略: {}", e.getMessage());
                }
                continue;
            }
            // 半死连接甄别：归还时残留字节说明上一轮响应没读干净（客户端提前断开、
            // 后端多发了字节），复用会把残留当成新响应的状态行 → "unexpected status line"。
            // 这里只看本地缓冲，不发起任何读。
            try {
                if (pooled.getInputStream().available() > 0) {
                    log.debug("[proxy] 丢弃有残留字节的池化连接");
                    pooled.close();
                    continue;
                }
            } catch (IOException e) {
                log.debug("[proxy] 探测池化连接失败，丢弃: {}", e.getMessage());
                try {
                    pooled.close();
                } catch (IOException ignored) {
                    // 关闭失败无需处理
                }
                continue;
            }
            return pooled;
        }
        Socket s = new Socket();
        s.connect(backend, connectTimeoutMs);
        s.setSoTimeout(readTimeoutMs);
        // 后端必须关 Nagle：请求头与请求体是两次 write，后端默认 Nagle 开启时
        // 第二个小段要等延迟 ACK（Linux 40ms）才发出去——实测 Linux 上 p50 恰为
        // 40000µs、只有 495 QPS。AbstractProxyServer 的后端 NODELAY 只管它自己
        // 创建的 Socket，这里自建 Socket 必须自己设。
        try {
            s.setTcpNoDelay(setting.isTcpNoDelay());
        } catch (java.net.SocketException e) {
            log.debug("[ProxyServer] 设置后端 Socket 的 TCP_NODELAY 失败: {}", e.getMessage());
        }
        return s;
    }

    /**
     * 归还后端连接：keep-alive 且池未满才复用，否则关闭。
     * @param socket 方法入参 socket
     * @param keepAlive keepAlive（布尔开关）
     */
    private void returnBackend(Socket socket, boolean keepAlive) {
        if (keepAlive && backendPool.size() < BACKEND_POOL_MAX
                && !socket.isClosed() && !socket.isInputShutdown() && !socket.isOutputShutdown()
                && isBackendUsable(socket)) {
            backendPool.offer(socket);
            return;
        }
        closeBackend(socket);
    }

    /**
     * 归还前的健康检查：后端可能在没有 {@code Connection: close} 的情况下直接关闭
     * （HTTP/1.0、某些代理、超时踢连接）。这类连接若被塞回池子，下一次借出写请求后
     * 读到的是 EOF 或上一条的尾声，表现就是 "unexpected status line"。
     *
     * <p>判定只看本地内核状态，不发起阻塞读：有可读字节（残留/EOF 标记）即不可复用。</p>
     *
     * @param socket 后端连接
     * @return true 表示可以放回池中
     */
    private boolean isBackendUsable(Socket socket) {
        try {
            java.io.InputStream in = socket.getInputStream();
            // available()>0 在「对端已 FIN」时返回 >0（读到 -1 的 EOF 标记），
            // 在「有多余字节」时同样 >0——两种情况都不该复用
            return in.available() <= 0;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 后端连接的输入流缓冲（按 Socket 缓存）。
     *
     * <p>响应头是逐字节读的；直接读原始 <code>SocketInputStream</code> 会变成「每字节一次系统调用」，
     * 一个响应头 100~200 字节就是 100~200 次 syscall。这里按 Socket 缓存同一个
     * {@link java.io.BufferedInputStream}，并且<b>必须复用同一个实例</b>：每请求新建会把
     * 多读出来的字节吞掉，keep-alive 复用即错位。</p>
     *
     * @param socket 后端连接
     * @return 缓冲输入流
     */
    private java.io.InputStream bufferedInput(Socket socket) {
        return backendStreams.computeIfAbsent(socket, s -> {
            try {
                return new java.io.BufferedInputStream(s.getInputStream(), 8192);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    /**
     * 关闭后端连接，并清掉它的输入流缓存。
     *
     * @param socket 连接
     */
    private void closeBackend(Socket socket) {
        backendStreams.remove(socket);
        try {
            socket.close();
        } catch (IOException e) {
            log.debug("[proxy] 关闭后端连接失败，已忽略: {}", e.getMessage());
        }
    }

    @Override
    protected void handleConnection(Socket clientSocket) {
        if (log.isDebugEnabled()) {
            log.debug("handleConnection: {}", clientSocket.getRemoteSocketAddress());
        }
        // 连接亲和：上一条请求用过的后端连接留在手里给下一请求（客户端断开/异常时兜底关闭）
        Socket carriedBackend = null;
        try (clientSocket) {
            clientSocket.setSoTimeout(readTimeoutMs);
            // BufferedInputStream 包装:readHeader 逐字节读但走内存缓冲,避免原生 read 系统调用开销
            InputStream in = new java.io.BufferedInputStream(clientSocket.getInputStream(), 8192);
            OutputStream out = clientSocket.getOutputStream();

            // IP 过滤器（若挂载）：在读取请求前拒绝，避免把请求打到后端
            if (!allowClient(clientSocket)) {
                writeSimple(out, 403, "Forbidden");
                return;
            }

            // keep-alive 循环：同一连接上处理多个 HTTP 请求
            while (true) {
                // 读 HTTP 请求头（直到空行）
                byte[] header;
                try {
                    header = readHeader(in);
                } catch (HeaderTooLargeException tooLarge) {
                    // 客户端问题（超长头/slowloris 灌头）：回 431 而不是静默断连，
                    // 否则调用方会误判成网络故障；也不进后端故障分支去重试。
                    log.debug("[proxy] 拒绝超大请求头: {}", tooLarge.getMessage());
                    writeSimple(out, 431, "Request Header Fields Too Large");
                    return;
                }
                if (header == null || header.length == 0) {
                    return;
                }
                // 请求行校验（与原 split(" ") 口径一致）：须有 \r\n，且第一个空格后到行尾
                // 至少还有一个非空格字符（split 会丢弃尾部空串，"GET " 只有一个 token）
                int crlf = indexOfCrlf(header, header.length);
                if (crlf <= 0) {
                    return;
                }
                int sp1 = indexOf(header, crlf, ' ', 0);
                if (sp1 < 0) {
                    return;
                }
                boolean hasSecondToken = false;
                for (int i = sp1 + 1; i < crlf; i++) {
                    if (header[i] != ' ') {
                        hasSecondToken = true;
                        break;
                    }
                }
                if (!hasSecondToken) {
                    return;
                }

                // 客户端是否要求 keep-alive（HTTP/1.1 默认 keep-alive；首条 Connection 头决定）
                boolean clientKeepAlive = !headerHasToken(header, header.length, H_CONNECTION, "close");
                // 请求体长度：字节级解析，避免整头 String 化与 split 分配
                int reqBodyLen = parseContentLength(header, header.length);
                if (headerHasToken(header, header.length, H_TRANSFER_ENCODING, "chunked")) {
                    // 请求带 chunked 体但本实现按 Content-Length 读：原样转发会让后端
                    // 按 chunked 一直等体，把后续请求字节当 chunk 解析（CL.TE 请求走私）。
                    // 宁可明确拒绝，也不能透传。
                    writeSimple(out, 400, "Bad Request: chunked request body unsupported");
                    return;
                }

                InetSocketAddress backend = targetResolver.resolve(null);
                if (backend == null || backend.getPort() <= 0) {
                    writeSimple(out, 502, "Bad Gateway: backend not resolved");
                    return;
                }

                Socket backendSocket = null;
                // 复用池连接可能已被后端关闭（半死连接）：IO 失败时剔除并重试一次新连接
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        // 连接亲和优先：上一条请求留下的后端连接直接用，避免每请求过一趟池子
                        // （池子要两次 available() 探测，且存在别人留下的半死连接）
                        backendSocket = carriedBackend != null ? carriedBackend : borrowBackend(backend);
                        carriedBackend = null;
                        OutputStream backOut = backendSocket.getOutputStream();
                        InputStream backIn = bufferedInput(backendSocket);

                        // 转发请求头（保留 method/path/版本，透传其余头）+ body
                        backOut.write(header);
                        byte[] body = readBody(in, reqBodyLen);
                        if (body.length > 0) {
                            backOut.write(body);
                        }
                        backOut.flush();

                        // 回传响应
                        byte[] respHeader = readHeader(backIn);
                        boolean backendKeepAlive = false;
                        if (respHeader != null) {
                            out.write(respHeader);
                            out.flush();
                            if (headerHasToken(respHeader, respHeader.length, H_TRANSFER_ENCODING, "chunked")) {
                                pipeChunked(backIn, out);
                                backendKeepAlive = !headerHasToken(respHeader, respHeader.length,
                                        H_CONNECTION, "close");
                            } else {
                                int cl = parseContentLength(respHeader, respHeader.length);
                                if (cl > 0) {
                                    pipeN(backIn, out, cl);
                                    backendKeepAlive = !headerHasToken(respHeader, respHeader.length,
                                            H_CONNECTION, "close");
                                } else {
                                    // 无长度（如 204/close-delimited）：读到 EOF，连接不可复用
                                    pipeRaw(backIn, out);
                                }
                            }
                        }
                        out.flush();
                        // 响应体完整读完后按连接亲和保留给下一请求，或归还池子/关闭
                        if (backendKeepAlive && clientKeepAlive) {
                            carriedBackend = backendSocket;
                        } else {
                            returnBackend(backendSocket, backendKeepAlive);
                        }
                        backendSocket = null;
                        break;
                    } catch (BodyTooLargeException tooLarge) {
                        // 客户端声明体过大：回 413，不能当后端故障重试
                        log.debug("[proxy] 拒绝超大请求体: {}", tooLarge.getMessage());
                        if (backendSocket != null) {
                            closeBackend(backendSocket);
                            backendSocket = null;
                        }
                        try {
                            writeSimple(out, 413, "Payload Too Large");
                        } catch (IOException writeEx) {
                            log.debug("[proxy] 回写 413 失败，已忽略: {}", writeEx.getMessage());
                        }
                        return;
                    } catch (HeaderTooLargeException tooLarge) {
                        // 后端响应头异常大：这是后端问题（不是客户端），直接 502 且不重试
                        log.debug("[proxy] 后端响应头超过上限: {}", tooLarge.getMessage());
                        if (backendSocket != null) {
                            closeBackend(backendSocket);
                            backendSocket = null;
                        }
                        try {
                            writeSimple(out, 502, "Bad Gateway: response header too large");
                        } catch (IOException writeEx) {
                            log.debug("[proxy] 回写 502 失败，已忽略: {}", writeEx.getMessage());
                        }
                        return;
                    } catch (IOException e) {
                        // 复用连接失败（坏连接）：关闭并重试一次（新连接）
                        if (backendSocket != null) {
                            closeBackend(backendSocket);
                            backendSocket = null;
                        }
                        if (attempt == 0) {
                            continue;
                        }
                        // 两次都失败：后端不可达（拒绝连接/超时）。给客户端一个明确的 502，
                        // 而不是直接关连接——否则排障时分不清「后端挂了」与「网络断了」。
                        try {
                            writeSimple(out, 502, "Bad Gateway: backend unreachable");
                        } catch (IOException writeEx) {
                            log.debug("[proxy] 回写 502 失败，已忽略: {}", writeEx.getMessage());
                        }
                        throw e;
                    } finally {
                        if (backendSocket != null) {
                            closeBackend(backendSocket);
                        }
                    }
                }
                if (log.isDebugEnabled()) {
                    // method/path 仅用于日志，按需解码（热路径零 String 分配）
                    int sp2 = indexOf(header, crlf, ' ', sp1 + 1);
                    int pathEnd = (sp2 < 0 ? crlf : sp2);
                    log.debug("http-proxy: {} {} -> {}: {}",
                            new String(header, 0, sp1, StandardCharsets.ISO_8859_1),
                            new String(header, sp1 + 1, pathEnd - sp1 - 1, StandardCharsets.ISO_8859_1),
                            backend.getHostString(), backend.getPort());
                }

                // 客户端不要求 keep-alive 或连接已关闭，退出循环
                if (!clientKeepAlive) {
                    break;
                }
            }
        } catch (IOException e) {
            log.debug("http-proxy 连接异常: {}", e.getMessage());
        } finally {
            // 客户端提前断开/异常时，手里还留着的后端连接必须关掉，否则泄漏到 GC
            if (carriedBackend != null) {
                closeBackend(carriedBackend);
            }
        }
    }

    /**
     * 读 HTTP 头（直到 \r\n\r\n），BufferedInputStream 包装后逐字节读已足够快且不吞 body。
     * <p>原实现逐字节 {@code ByteArrayOutputStream.write}（内部 synchronized），
     * 一个 100~200 字节的头就是同数量级的监视器获取；这里改为线程内普通数组 +
     * 按需倍增，热路径无锁、无每请求分配（缓冲随线程复用，返回值为精确长度副本）。</p>
     *
     * @param in 方法入参 in
     * @return 头字节（精确长度）；流起始即 EOF 时返回 null
     * @throws IOException 异常
     */
    private byte[] readHeader(InputStream in) throws IOException {
        byte[] buf = HEADER_BUF.get();
        // 块读 + mark/reset：先 mark，块读一段，找到头结束位置后 reset 并顺序读回
        // 恰好 [0, headEnd) 字节。这样「头之后多读到的体内字节」仍完整留在流里，
        // 后续 readBody / 下一个请求的 readHeader 照常从同一个流取——不会吞请求体。
        // 相比原来「每字节一次 read() + 末尾 copyOf」，省掉逐字节调用与一次整头拷贝。
        in.mark(HEADER_MARK_LIMIT);
        int pos = 0;
        int prevPrev = -1;
        int prev = -1;
        int headEnd = -1;
        final int chunk = 1024;
        while (headEnd < 0) {
            if (pos + chunk > HEADER_MARK_LIMIT) {
                // 超过 mark 上限：reset 后按旧实现逐字节继续（保证大头的正确性）
                in.reset();
                return readHeaderBytewise(in, buf, pos);
            }
            if (pos + chunk > buf.length) {
                int want = Math.min(buf.length + chunk, MAX_HEADER_SIZE);
                buf = java.util.Arrays.copyOf(buf, want);
                HEADER_BUF.set(buf);
            }
            int n = in.read(buf, pos, chunk);
            if (n < 0) {
                if (pos == 0) {
                    return null;
                }
                byte[] partial = new byte[pos];
                System.arraycopy(buf, 0, partial, 0, pos);
                return partial;
            }
            int end = pos + n;
            for (int i = pos; i < end; i++) {
                int b = buf[i] & 0xFF;
                if (b == '\n' && prev == '\r' && prevPrev == '\n') {
                    headEnd = i + 1;
                    break;
                }
                prevPrev = prev;
                prev = b;
            }
            pos = end;
        }
        // 把多读的字节退回流里，再顺序读回恰好 headEnd 字节
        in.reset();
        if (buf.length < headEnd) {
            buf = java.util.Arrays.copyOf(buf, headEnd);
            HEADER_BUF.set(buf);
        }
        int read = 0;
        while (read < headEnd) {
            int n = in.read(buf, read, headEnd - read);
            if (n < 0) {
                throw new IOException("连接提前关闭");
            }
            read += n;
        }
        byte[] exact = new byte[headEnd];
        System.arraycopy(buf, 0, exact, 0, headEnd);
        return exact;
    }

    /**
     * 读取请求体（按调用方已解析的 Content-Length）。
     * @param in 方法入参 in
     * @param len 请求体长度（&le;0 表示无请求体）
     * @return 请求体字节；无请求体时返回共享空数组
     * @throws IOException 异常
     */
    /**
     * 超大请求头的兜底：逐字节读到头结束（与块读之前的行为一致）。
     *
     * <p>只有在头超过 {@link #HEADER_MARK_LIMIT} 时才会走到，正常请求永不进入。
     * 调用前已 {@code in.reset()}，且 {@code already}/{@code buf} 里的前若干字节
     * 需要保留——这里直接从头重新逐字节读，语义与旧实现相同。</p>
     *
     * @param in     输入流（已 reset 到起点）
     * @param scratch 复用缓冲
     * @param lookbehind 预留（未使用，保持签名一致）
     * @return 头字节
     * @throws IOException 读失败
     */
    private byte[] readHeaderBytewise(InputStream in, byte[] scratch, int lookbehind) throws IOException {
        byte[] buf = scratch;
        int pos = 0;
        int prevPrev = -1;
        int prev = -1;
        int b;
        while ((b = in.read()) != -1) {
            if (pos == buf.length) {
                if (pos >= MAX_HEADER_SIZE) {
                    throw new HeaderTooLargeException();
                }
                buf = java.util.Arrays.copyOf(buf, Math.min(buf.length * 2, MAX_HEADER_SIZE));
                HEADER_BUF.set(buf);
            }
            buf[pos++] = (byte) b;
            if (b == '\n' && prev == '\r' && prevPrev == '\n') {
                break;
            }
            prevPrev = prev;
            prev = b;
        }
        return pos == 0 ? null : java.util.Arrays.copyOf(buf, pos);
    }

    private byte[] readBody(InputStream in, int len) throws IOException {
        if (len > 0) {
            if (len > MAX_DECLARED_BODY) {
                // Content-Length 由客户端声明：不设限时 new byte[len] 可直接 OOM
                throw new BodyTooLargeException(len);
            }
            byte[] body = new byte[len];
            int read = 0;
            while (read < len) {
                int r = in.read(body, read, len - read);
                if (r == -1) {
                    break;
                }
                read += r;
            }
            return body;
        }
        return EMPTY_BODY;
    }

    /**
     * 声明体长超过上限（客户端侧问题，应回 413 而不是当成后端故障）。
     */
    static final class BodyTooLargeException extends IOException {
        BodyTooLargeException(int len) {
            super("请求体声明过大: " + len);
        }
    }

    /**
     * 请求/响应头超过 {@link #MAX_HEADER_SIZE}。
     *
     * <p>必须与普通 IO 异常区分开：请求头超限是客户端问题（回 431），丢进
     * 「后端故障」分支会误报 502 并重试一次；响应头超限是后端问题（回 502
     * 且不重试）。</p>
     */
    static final class HeaderTooLargeException extends IOException {
        HeaderTooLargeException() {
            super("HTTP 头超过 " + MAX_HEADER_SIZE + " 字节");
        }
    }

    /**
     * 在 [from, end) 内查找字符 c 首次出现位置。
     *
     * @param h    头字节
     * @param end  搜索终点（不含）
     * @param c    目标字符（ASCII）
     * @param from 搜索起点
     * @return 首次出现下标；未找到返回 -1
     */
    private static int indexOf(byte[] h, int end, char c, int from) {
        byte target = (byte) c;
        for (int i = from; i < end; i++) {
            if (h[i] == target) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 查找首个 \r\n 序列下标。
     *
     * @param h   头字节
     * @param len 有效长度
     * @return \r 的下标；未找到返回 -1
     */
    private static int indexOfCrlf(byte[] h, int len) {
        for (int i = 0; i + 1 < len; i++) {
            if (h[i] == '\r' && h[i + 1] == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 首个以 {@code name} 开头的头行是否含 token（忽略大小写）。
     *
     * <p>口径与原 {@code connectionClose} 一致：由<b>第一条</b>同名头决定结果。
     * {@code transfer-encoding} 亦按行匹配（原 containsIgnoreCase 对
     * "gzip, chunked" 这类多编码值会漏判，此处按值内 token 判定更准确）。</p>
     *
     * @param h     头字节
     * @param len   有效长度
     * @param name  头名（含冒号，ASCII 小写）
     * @param token 目标 token（ASCII）
     * @return 是否包含
     */
    private static boolean headerHasToken(byte[] h, int len, byte[] name, String token) {
        int start = 0;
        while (start < len) {
            int e = start;
            while (e < len && h[e] != '\n') {
                e++;
            }
            int eNoCr = (e > start && h[e - 1] == '\r') ? e - 1 : e;
            if (startsWithIgnoreCase(h, start, eNoCr, name)) {
                return regionContainsIgnoreCase(h, start, eNoCr, token);
            }
            start = e + 1;
        }
        return false;
    }

    /**
     * 解析首个 Content-Length 头的值；缺失/非法/溢出/负数一律返回 0。
     * <p>与原实现口径一致：原 {@code Integer.parseInt} 抛异常归 0、负值在调用方
     * {@code >0} 判定下与 0 等价；这里直接收敛为 0。</p>
     *
     * @param h   头字节
     * @param len 有效长度
     * @return 内容长度（非负）；无有效值时为 0
     */
    private static int parseContentLength(byte[] h, int len) {
        int start = 0;
        while (start < len) {
            int e = start;
            while (e < len && h[e] != '\n') {
                e++;
            }
            int eNoCr = (e > start && h[e - 1] == '\r') ? e - 1 : e;
            if (startsWithIgnoreCase(h, start, eNoCr, H_CONTENT_LENGTH)) {
                return parseHeaderNumber(h, start + H_CONTENT_LENGTH.length, eNoCr);
            }
            start = e + 1;
        }
        return 0;
    }

    /**
     * 解析头值里的十进制数（跳过前后空白；非法/溢出返回 0）。
     *
     * @param h    头字节
     * @param from 值起点（头名之后）
     * @param end  行尾（不含 CRLF）
     * @return 数值；非法时 0
     */
    private static int parseHeaderNumber(byte[] h, int from, int end) {
        int i = from;
        while (i < end && (h[i] == ' ' || h[i] == '\t')) {
            i++;
        }
        boolean negative = false;
        if (i < end && (h[i] == '-' || h[i] == '+')) {
            negative = h[i] == '-';
            i++;
        }
        long value = 0;
        boolean anyDigit = false;
        while (i < end && h[i] >= '0' && h[i] <= '9') {
            value = value * 10 + (h[i] - '0');
            if (value > Integer.MAX_VALUE) {
                return 0;
            }
            anyDigit = true;
            i++;
        }
        if (!anyDigit) {
            return 0;
        }
        while (i < end && (h[i] == ' ' || h[i] == '\t')) {
            i++;
        }
        // 尾部仍有非空白字符 → 非法（原 parseInt 会抛 NumberFormatException → 0）
        if (i != end) {
            return 0;
        }
        // 负数在调用方「>0 才有 body」的语义下与 0 等价
        return negative ? 0 : (int) value;
    }

    /**
     * 行前缀匹配（ASCII 忽略大小写，仅字母做大小写翻转）。
     *
     * @param h     头字节
     * @param start 行起点
     * @param end   行终点（不含）
     * @param name  头名常量（ASCII 小写）
     * @return 是否匹配
     */
    private static boolean startsWithIgnoreCase(byte[] h, int start, int end, byte[] name) {
        if (end - start < name.length) {
            return false;
        }
        for (int i = 0; i < name.length; i++) {
            int bb = h[start + i] & 0xFF;
            int cc = name[i] & 0xFF;
            if (bb != cc && !(isAsciiAlpha(cc) && bb == (cc ^ 0x20))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 区间内 token 包含判断（ASCII 忽略大小写）。
     *
     * @param h     头字节
     * @param from 起点
     * @param end   终点（不含）
     * @param token 目标 token（ASCII）
     * @return 是否包含
     */
    private static boolean regionContainsIgnoreCase(byte[] h, int from, int end, String token) {
        int tl = token.length();
        if (tl == 0) {
            return true;
        }
        for (int i = from, limit = end - tl; i <= limit; i++) {
            int j = 0;
            while (j < tl) {
                int bb = h[i + j] & 0xFF;
                int cc = token.charAt(j) & 0xFF;
                if (bb != cc && !(isAsciiAlpha(cc) && bb == (cc ^ 0x20))) {
                    break;
                }
                j++;
            }
            if (j == tl) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否 ASCII 字母。
     *
     * @param c 字符（0~255）
     * @return 是否字母
     */
    private static boolean isAsciiAlpha(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /**
     * 头名常量转 ASCII 字节数组。
     *
     * @param s ASCII 字符串
     * @return 字节数组
     */
    private static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < s.length(); i++) {
            b[i] = (byte) s.charAt(i);
        }
        return b;
    }

    /**
     * 原样泵送响应体（close-delimited，读到 EOF）。
     * @param in 方法入参 in
     * @param out 方法入参 out
     * @throws IOException 异常
     */
    private void pipeRaw(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = PIPE_BUF.get();
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
            out.flush();
        }
    }

    /**
     * 精确读取并转发 {@code length} 字节（Content-Length 响应体，避免 keep-alive 连接阻塞到超时）。
     * @param in 方法入参 in
     * @param length 长度
     * @param out 方法入参 out
     * @throws IOException 异常
     */
    private void pipeN(InputStream in, OutputStream out, int length) throws IOException {
        byte[] buffer = PIPE_BUF.get();
        int remaining = length;
        while (remaining > 0) {
            int n = in.read(buffer, 0, Math.min(buffer.length, remaining));
            if (n == -1) {
                return;
            }
            out.write(buffer, 0, n);
            remaining -= n;
        }
        out.flush();
    }

    /**
     * 按 chunked 编码解析并转发响应体（直到 0 长度 chunk 后的终止 CRLF）。
     * @param in 方法入参 in
     * @param out 方法入参 out
     * @throws IOException 异常
     */
    private void pipeChunked(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = PIPE_BUF.get();
        while (true) {
            // 读 chunk 大小行（hex + CRLF）
            int size = 0;
            boolean sizeParsed = false;
            while (!sizeParsed) {
                int b = in.read();
                if (b == -1) {
                    return;
                }
                if (b == '\r') {
                    in.read(); // \n
                    sizeParsed = true;
                } else if (b >= '0' && b <= '9') {
                    size = size * 16 + (b - '0');
                } else if (b >= 'a' && b <= 'f') {
                    size = size * 16 + (b - 'a' + 10);
                } else if (b >= 'A' && b <= 'F') {
                    size = size * 16 + (b - 'A' + 10);
                }
            }
            if (size <= 0) {
                // 0 长度 chunk：读终止 CRLF
                in.read();
                in.read();
                return;
            }
            // 转发 chunk 数据
            int remaining = size;
            while (remaining > 0) {
                int n = in.read(buffer, 0, Math.min(buffer.length, remaining));
                if (n == -1) {
                    return;
                }
                out.write(buffer, 0, n);
                remaining -= n;
            }
            in.read(); // chunk 后的 CR
            in.read(); // LF
            out.flush();
        }
    }

    /**
     * 写入Simple。
     * <p>HTTP 头部的固定前/后缀在常量池复用，只动态拼接状态码与 Content-Length，
     * 避免整段响应重复编码。</p>
     *
     * @param out 方法入参 out
     * @param code 编码，不允许为 null
     * @param msg 消息，不允许为 null
     * @throws IOException 当执行过程不满足前置条件时
     */
    private void writeSimple(OutputStream out, int code, String msg) throws IOException {
        byte[] body = (msg == null ? "" : msg).getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder(96);
        head.append("HTTP/1.1 ").append(code).append(' ')
                .append(reasonPhrase(code)).append("\r\n")
                .append("Content-Type: text/plain\r\n")
                .append("Content-Length: ").append(body.length).append("\r\n")
                .append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    /**
     * 状态码 → HTTP 原因短语。
     *
     * <p>写自造错误响应时不能一律用 {@code Error}：客户端/中间设备按原因短语
     * 做日志与重试判定时会把 431、413 也当成不可识别错误。</p>
     *
     * @param code 状态码
     * @return 原因短语
     */
    private static String reasonPhrase(int code) {
        switch (code) {
            case 400:
                return "Bad Request";
            case 403:
                return "Forbidden";
            case 413:
                return "Payload Too Large";
            case 431:
                return "Request Header Fields Too Large";
            case 502:
                return "Bad Gateway";
            default:
                return "Error";
        }
    }
}
