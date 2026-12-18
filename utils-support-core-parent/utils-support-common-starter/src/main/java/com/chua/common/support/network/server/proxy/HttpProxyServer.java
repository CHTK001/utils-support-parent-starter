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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * JDK HTTP 反向代理服务器（基于 {@link AbstractProxyServer} 骨架）。
 *
 * <p>数据面是<b>字节级中继</b>：请求方向只扫描请求头（判定 431 / 413 / chunked 走私），
 * 头一通过就把头与体按字节原样写给后端；响应方向完全不解析，读到什么转发什么。
 * 以前「每请求解析请求头 + 解析响应头 + 池化后端连接」的写法每请求要 3~4 次写系统调用，
 * 且响应必须按 Content-Length/chunked 精确读完才能归还连接，是吞吐上不去的根因。</p>
 *
 * <p>与 {@code aio-http-proxy} / {@code vertx-http-proxy} 的差异只在 I/O 模型：本实现是
 * 阻塞版（一个客户端连接一条虚拟线程 + 一条响应泵线程），不需要事件循环。</p>
 *
 * <p>安全口径：</p>
 * <ul>
 *   <li>请求头超过 {@link #MAX_HEADER_SIZE} → 431 并断开（不静默断连）</li>
 *   <li>声明体超过 {@link #MAX_DECLARED_BODY} → 413（不按声明值分配内存）</li>
 *   <li>带 {@code Transfer-Encoding: chunked} 的请求体一律 400：本实现按 Content-Length 转发，
 *       透传 chunked 会让后端把后续请求字节当 chunk 体解析（CL.TE 走私）</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"http-proxy"})
public class HttpProxyServer extends AbstractProxyServer {

    /**
     * 后端目标解析器
     */
    protected final ProxyTargetResolver<InetSocketAddress> targetResolver;
    /**
     * 后端连接超时（毫秒）
     */
    protected final int connectTimeoutMs;
    /**
     * 读超时（毫秒）
     */
    protected final int readTimeoutMs;

    /**
     * 节点的路径改写过滤器（懒解析；字节中继代理不跑过滤器链，靠它在转发前改请求行）。
     */
    private volatile com.chua.common.support.network.server.filter.RequestRewriteServerFilter rewriteFilter;
    /**
     * 是否已经解析过改写过滤器（避免每请求遍历过滤器列表）。
     */
    private volatile boolean rewriteResolved;

    /**
     * 单个请求声明体的上限（Content-Length 由客户端声明，必须设限）。
     */
    private static final int MAX_DECLARED_BODY = 256 << 20;

    /**
     * 单个请求头的大小上限（64 KB，与另两个 HTTP 代理实现对齐）。
     */
    private static final int MAX_HEADER_SIZE = 65536;

    /**
     * 请求方向读缓冲（64 KB）：一次读得越大，聚合写省下的系统调用越多。
     */
    private static final int READ_CHUNK = 65536;

    /**
     * 请求方向聚合写出缓冲（64 KB）：一次 read 事件里读到的多条请求
     * 合并成一次 write，而不是「每请求一次头 + 一次体」。
     */
    private static final int OUT_CHUNK = 65536;

    /**
     * 体块超过该阈值就跳过聚合，直接从读缓冲写出（避免大报文多一次整段拷贝）。
     */
    private static final int OUT_DIRECT = 32768;

    /**
     * 头名常量（ASCII 小写字节），供字节级扫描做忽略大小写前缀匹配，避免中间 String。
     */
    private static final byte[] H_CONTENT_LENGTH = ascii("content-length:");
    private static final byte[] H_TRANSFER_ENCODING = ascii("transfer-encoding:");

    /**
     * 请求方向读缓冲（线程内复用）。
     */
    private static final ThreadLocal<byte[]> READ_BUF = ThreadLocal.withInitial(() -> new byte[READ_CHUNK]);

    /**
     * 请求方向聚合写缓冲（线程内复用）。
     */
    private static final ThreadLocal<byte[]> OUT_BUF = ThreadLocal.withInitial(() -> new byte[OUT_CHUNK]);

    /**
     * 请求头累积缓冲（线程内复用，按需倍增到 {@link #MAX_HEADER_SIZE}）。
     */
    private static final ThreadLocal<byte[]> HEAD_BUF = ThreadLocal.withInitial(() -> new byte[1024]);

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
     * CONNECT 请求行的目标（authority 形式 host:port）。
     */
    private static final byte[] B_CONNECT = ascii("CONNECT");

    @Override
    protected void handleConnection(Socket clientSocket) {
        if (log.isDebugEnabled()) {
            log.debug("handleConnection: {}", clientSocket.getRemoteSocketAddress());
        }
        try (clientSocket) {
            clientSocket.setSoTimeout(readTimeoutMs);
            InputStream in = new java.io.BufferedInputStream(clientSocket.getInputStream(), READ_CHUNK);
            OutputStream out = clientSocket.getOutputStream();

            // IP 名单/防火墙过滤器（若挂载）：在读取请求前拒绝，避免把请求打到后端
            if (!allowClient(clientSocket)) {
                respondAndClose(clientSocket, out, 403, "Forbidden");
                return;
            }
            // 首个请求头先读出来判定：CONNECT 走隧道分支（TLS/HTTPS 流量靠它穿透），
            // 其它请求把已读到的头字节直接交给中继继续用——不做 mark/reset：
            // mark 会让 BufferedInputStream 在 marklimit 内放弃缓冲前移（实测 d2/d4 −10%），
            // 且头超过 marklimit 时 reset 会抛 "Resetting to invalid mark"。
            byte[] firstHead = readFirstHead(clientSocket, in, out);
            if (firstHead == null) {
                return;
            }
            if (startsWithIgnoreCase(firstHead, 0, firstHead.length, B_CONNECT)) {
                // CONNECT 是正向代理语义：目标由请求行给出，不走 targetResolver
                handleConnect(clientSocket, in, out, firstHead);
                return;
            }
            // 首头同样要过安全判定（chunked 走私 / 声明体超限），否则它们会绕过
            // validateHead 直接进中继，表现为「请求被吞掉、连接无响应」
            if (!validateHead(clientSocket, firstHead, firstHead.length, out)) {
                return;
            }
            InetSocketAddress backend = targetResolver.resolve(null);
            if (backend == null || backend.getPort() <= 0) {
                respondAndClose(clientSocket, out, 502, "Bad Gateway: backend not resolved");
                return;
            }

            Socket backendSocket;
            try {
                // 一条客户端连接对一条后端连接（连接亲和）：不再维护共享池，
                // 也就不存在「借到别人留下的半死连接/残留字节」这一类错位。
                backendSocket = createBackendSocket(backend, connectTimeoutMs, readTimeoutMs);
            } catch (IOException e) {
                log.debug("[http-proxy] 连接后端失败 {}:{} — {}",
                        backend.getHostString(), backend.getPort(), e.getMessage());
                respondAndClose(clientSocket, out, 502, "Bad Gateway: backend unreachable");
                return;
            }
            try {
                relay(clientSocket, in, out, backendSocket, firstHead);
            } finally {
                closeQuietly(backendSocket);
            }
        } catch (IOException e) {
            log.debug("http-proxy 连接异常: {}", e.getMessage());
        }
    }

    /**
     * 读第一个请求头（到 {@code \r\n\r\n}），超限回 431、EOF 直接断开。
     *
     * @param client 客户端连接（回写错误用）
     * @param in     客户端输入
     * @param out    客户端输出
     * @return 头字节；EOF 返回 null
     * @throws IOException 读写失败
     */
    private byte[] readFirstHead(Socket client, InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1024];
        int len = 0;
        int b;
        while ((b = in.read()) != -1) {
            if (len == buf.length) {
                if (len >= MAX_HEADER_SIZE) {
                    // 与中继续上的超限口径一致：回 431 而不是静默断连
                    log.debug("[http-proxy] 首个请求头超过 {} 字节，回 431", MAX_HEADER_SIZE);
                    respondAndClose(client, out, 431, "Request Header Fields Too Large");
                    return null;
                }
                buf = java.util.Arrays.copyOf(buf, Math.min(buf.length * 2, MAX_HEADER_SIZE));
            }
            buf[len++] = (byte) b;
            if (len >= 4 && b == '\n' && buf[len - 2] == '\r'
                    && buf[len - 3] == '\n' && buf[len - 4] == '\r') {
                // 必须返回精确长度：直接返回 1KB 原数组会把未填充的 0 字节一起写进后端，
                // 后端读到垃圾头后立刻断开（表现为 curl 000 / 整条连接被重置）
                return java.util.Arrays.copyOf(buf, len);
            }
        }
        return len == 0 ? null : java.util.Arrays.copyOf(buf, len);
    }

    /**
     * CONNECT 隧道：连请求行给出的目标 → 回 {@code 200 Connection Established} → 双向字节泵。
     *
     * <p>这是 HTTPS 穿透的唯一路径：TLS 握手发生在隧道内，代理只看到密文。
     * 目标解析失败/不可达回 502（CONNECT 的语义错误码），不再静默断连。</p>
     *
     * @param clientSocket 客户端连接
     * @param clientIn     客户端输入（已消费 CONNECT 头）
     * @param clientOut    客户端输出
     * @param head         CONNECT 请求头
     * @throws IOException 回写或建连失败
     */
    private void handleConnect(Socket clientSocket, InputStream clientIn,
                                OutputStream clientOut, byte[] head) throws IOException {
        String authority = connectTarget(head);
        if (authority == null) {
            respondAndClose(clientSocket, clientOut, 400, "Bad Request: malformed CONNECT target");
            return;
        }
        String host = authority;
        int port = 443;
        int colon = authority.lastIndexOf(':');
        if (colon > 0 && colon < authority.length() - 1) {
            try {
                port = Integer.parseInt(authority.substring(colon + 1).trim());
                host = authority.substring(0, colon);
            } catch (NumberFormatException ignored) {
                // 无端口形式：保持 443
            }
        }
        Socket target;
        try {
            target = createBackendSocket(new InetSocketAddress(host, port), connectTimeoutMs, readTimeoutMs);
        } catch (IOException e) {
            log.debug("[http-proxy] CONNECT 建连失败 {}:{} — {}", host, port, e.getMessage());
            respondAndClose(clientSocket, clientOut, 502, "Bad Gateway: tunnel target unreachable");
            return;
        }
        // 200 应答必须在隧道数据之前发出；失败也要排空再关（防 RST 冲掉响应）
        try {
            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            clientOut.flush();
        } catch (IOException e) {
            closeQuietly(target);
            return;
        }
        // 双向字节泵：任一方向结束即关两端（与 forwardBidirectional 同语义，但复用本类连接生命周期）
        try (target) {
            CompletableFuture<Void> back2client = CompletableFuture.runAsync(() -> {
                try {
                    forward(target.getInputStream(), clientOut);
                } catch (Exception ignored) {
                    // forward 自身已吞异常
                } finally {
                    closeQuietly(clientSocket);
                    closeQuietly(target);
                }
            }, pumpPool);
            try {
                forward(clientIn, target.getOutputStream());
            } catch (Exception ignored) {
                // forward 自身已吞异常
            } finally {
                try {
                    target.shutdownOutput();
                } catch (IOException ignored) {
                    // 已关闭
                }
            }
            try {
                back2client.get(Math.max(1, readTimeoutMs), TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // 超时/中断：下面的 close 会解除泵的阻塞
            } finally {
                closeQuietly(clientSocket);
                closeQuietly(target);
            }
        }
    }

    /**
     * 取 CONNECT 请求行的目标（第二个 token，authority 形式），并要求版本 token 合法。
     *
     * @param head 请求头
     * @return host[:port]；格式非法返回 null（调用方回 400）
     */
    private static String connectTarget(byte[] head) {
        int crlf = indexOfCrlf(head, head.length);
        if (crlf <= 0) {
            return null;
        }
        int sp1 = indexOf(head, crlf, ' ', 0);
        if (sp1 <= 0) {
            return null;
        }
        int sp2 = indexOf(head, crlf, ' ', sp1 + 1);
        // 必须是 "CONNECT host:port HTTP/1.x"：缺版本或目标为空都算坏请求，
        // 否则会把 "HTTP/1.1" 本身当成主机名去建连（表现为 502 而不是 400）
        if (sp2 <= sp1 + 1 || sp2 >= crlf) {
            return null;
        }
        if (!startsWithIgnoreCase(head, sp2 + 1, crlf, ascii("HTTP/"))) {
            return null;
        }
        return new String(head, sp1 + 1, sp2 - sp1 - 1, StandardCharsets.US_ASCII).trim();
    }

    /**
     * 回写错误响应后优雅关闭：先把客户端残留输入读掉再关。
     *
     * <p>直接 {@code write + close} 时，套接字里若还有未读的请求字节（例如后端不可达
     * 时我们根本没读请求体），close 会让内核发 RST，把刚写出的响应冲掉——客户端只能
     * 看到「连接被重置」（curl 000），分不清是代理拒绝还是网络故障。</p>
     *
     * @param client 客户端连接
     * @param out    客户端输出
     * @param code   状态码
     * @param msg    响应体文案
     */
    private void respondAndClose(Socket client, OutputStream out, int code, String msg) {
        try {
            writeSimple(out, code, msg);
        } catch (IOException e) {
            log.debug("[http-proxy] 回写 {} 失败: {}", code, e.getMessage());
        }
        try {
            client.shutdownOutput();
            client.setSoTimeout(100);
            InputStream in = client.getInputStream();
            byte[] tmp = new byte[4096];
            long deadline = System.currentTimeMillis() + 300;
            while (System.currentTimeMillis() < deadline) {
                if (in.read(tmp) < 0) {
                    break;
                }
            }
        } catch (Exception ignored) {
            // 读超时/已关闭：直接关
        }
    }

    /**
     * 双向中继：请求方向本线程扫描请求头后按字节转发，响应方向交给一条泵线程整段直通。
     *
     * @param clientSocket 客户端连接
     * @param clientIn     客户端输入（已缓冲）
     * @param clientOut    客户端输出
     * @param backend      后端连接
     * @param firstHead    已预读的首个请求头（CONNECT 判定用过的，继续转发给后端）
     */
    private void relay(Socket clientSocket, InputStream clientIn, OutputStream clientOut,
                       Socket backend, byte[] firstHead) {
        OutputStream backOut;
        InputStream backIn;
        try {
            backOut = backend.getOutputStream();
            backIn = backend.getInputStream();
        } catch (IOException e) {
            log.debug("[http-proxy] 获取后端流失败: {}", e.getMessage());
            return;
        }
        // 预读的首个头先行发出（安全判定已通过），并把它的请求体长度作为中继初始状态：
        // 否则 forwardRequests 会以 inHead=true 起步，把首个请求的体当成下一个请求头解析
        long firstBody = parseContentLength(firstHead, firstHead.length);
        // 首个请求头不经 forwardRequests：这里也要按 request-rewrite 改请求行，否则只改写 keep-alive 的后续请求
        byte[] rewrittenFirst = applyRewrite(firstHead, firstHead.length);
        try {
            backOut.write(rewrittenFirst, 0, rewrittenFirst.length);
            backOut.flush();
        } catch (IOException e) {
            log.debug("[http-proxy] 写首个请求头失败: {}", e.getMessage());
            return;
        }
        // 响应方向：不解析响应，读到什么转发什么；结束即关两端（与 tcp-proxy 同模型）
        CompletableFuture<Void> responsePump = CompletableFuture.runAsync(() -> {
            try {
                forward(backIn, clientOut);
            } catch (Exception ignored) {
                // forward 自身已吞异常
            } finally {
                closeQuietly(clientSocket);
                closeQuietly(backend);
            }
        }, pumpPool);
        try {
            forwardRequests(clientSocket, clientIn, backOut, clientOut, firstBody);
        } catch (IOException e) {
            if (log.isDebugEnabled()) {
                log.debug("[http-proxy] 请求方向结束: {}", e.getMessage());
            }
        } finally {
            // 客户端方向结束：关后端输出让后端收尾响应，再等响应泵退出
            try {
                backend.shutdownOutput();
            } catch (IOException ignored) {
                // 已关闭
            }
        }
        try {
            responsePump.get(Math.max(1, readTimeoutMs), TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // 超时/中断：下面的 close 会解除泵的阻塞
        } finally {
            closeQuietly(clientSocket);
            closeQuietly(backend);
        }
    }

    /**
     * 请求方向转发：扫描请求头做安全判定，头通过后把头与体按字节写给后端。
     *
     * <p>聚合写：一次 {@code read} 事件里读到的全部字节（头 + 体，可能跨多条管线化请求）
     * 先累积到线程内缓冲，事件末尾一次 {@code write} 发出去。这是与 {@code tcp-proxy}
     * 对齐的关键——旧实现「每请求写头 + 写体」在 depth=4 下要 8 次写，这里只要 1 次。</p>
     *
     * @param clientIn  客户端输入
     * @param backOut   后端输出
     * @param clientOut 客户端输出（仅用于回写 400/413/431）
     * @param firstBody 首个请求头已发出的请求体长度（作为中继初始状态）
     * @throws IOException 读失败或客户端按规矩被拒绝
     */
    /**
     * 按节点的 request-rewrite 配置改写请求行中的路径（不跑过滤器链的代理也能生效）。
     *
     * @param head    请求头字节
     * @param headLen 有效长度
     * @return 改写后的头（无需改写时返回原数组，调用方用引用比较判断）
     */
    private byte[] applyRewrite(byte[] head, int headLen) {
        com.chua.common.support.network.server.filter.RequestRewriteServerFilter filter = rewriteFilter();
        if (filter == null) {
            return head;
        }
        int sp1 = -1;
        int sp2 = -1;
        for (int i = 0; i < headLen; i++) {
            byte b = head[i];
            if (b == '\r' || b == '\n') {
                break;
            }
            if (b == ' ') {
                if (sp1 < 0) {
                    sp1 = i;
                } else {
                    sp2 = i;
                    break;
                }
            }
        }
        if (sp1 < 0 || sp2 <= sp1 + 1) {
            return head;
        }
        String target = new String(head, sp1 + 1, sp2 - sp1 - 1, java.nio.charset.StandardCharsets.ISO_8859_1);
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? "" : target.substring(q);
        String rewritten = filter.rewrite(path);
        if (rewritten == null || rewritten.isEmpty() || rewritten.equals(path)) {
            return head;
        }
        byte[] newTarget = (rewritten + query).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        byte[] out = new byte[headLen - target.length() + newTarget.length];
        System.arraycopy(head, 0, out, 0, sp1 + 1);
        System.arraycopy(newTarget, 0, out, sp1 + 1, newTarget.length);
        System.arraycopy(head, sp2, out, sp1 + 1 + newTarget.length, headLen - sp2);
        return out;
    }

    /**
     * 懒解析节点上的 request-rewrite 过滤器（一次解析，之后热更新的参数改的是同一实例）。
     *
     * @return 过滤器；节点没挂时返回 null
     */
    private com.chua.common.support.network.server.filter.RequestRewriteServerFilter rewriteFilter() {
        if (rewriteResolved) {
            return rewriteFilter;
        }
        synchronized (this) {
            if (!rewriteResolved) {
                for (com.chua.common.support.network.server.filter.ServerFilter filter : getFilters()) {
                    if (filter instanceof com.chua.common.support.network.server.filter.RequestRewriteServerFilter rw) {
                        rewriteFilter = rw;
                        break;
                    }
                }
                rewriteResolved = true;
            }
        }
        return rewriteFilter;
    }

    private void forwardRequests(Socket client, InputStream clientIn, OutputStream backOut,
                                 OutputStream clientOut, long firstBody) throws IOException {
        byte[] readBuf = READ_BUF.get();
        byte[] outBuf = OUT_BUF.get();
        byte[] head = HEAD_BUF.get();
        int headLen = 0;
        // 首个头已由 relay 发出：从中继它的体开始，而不是重新找头
        long bodyLeft = firstBody;
        boolean inHead = firstBody <= 0;
        while (true) {
            int n = clientIn.read(readBuf, 0, readBuf.length);
            if (n < 0) {
                return;
            }
            int pos = 0;
            int outLen = 0;
            while (pos < n) {
                if (!inHead) {
                    int take = (int) Math.min(bodyLeft, (long) (n - pos));
                    if (take >= OUT_DIRECT) {
                        // 大块体直接写，避免多一次整段拷贝
                        if (outLen > 0) {
                            backOut.write(outBuf, 0, outLen);
                            outLen = 0;
                        }
                        backOut.write(readBuf, pos, take);
                    } else {
                        if (outLen + take > outBuf.length) {
                            backOut.write(outBuf, 0, outLen);
                            outLen = 0;
                        }
                        outLen = append(outBuf, outLen, readBuf, pos, take);
                    }
                    pos += take;
                    bodyLeft -= take;
                    if (bodyLeft == 0) {
                        inHead = true;
                    }
                    continue;
                }
                // 头：逐字节并入累积缓冲，直到 \r\n\r\n
                int end = -1;
                while (pos < n) {
                    byte b = readBuf[pos++];
                    if (headLen == head.length) {
                        if (headLen >= MAX_HEADER_SIZE) {
                            // 客户端问题：回 431 再断开，不静默断连
                            log.debug("[http-proxy] 请求头超过 {} 字节，回 431", MAX_HEADER_SIZE);
                            respondAndClose(client, clientOut, 431, "Request Header Fields Too Large");
                            throw new IOException("请求头超过上限");
                        }
                        head = java.util.Arrays.copyOf(head, Math.min(head.length * 2, MAX_HEADER_SIZE));
                        HEAD_BUF.set(head);
                    }
                    head[headLen++] = b;
                    if (headLen >= 4 && b == '\n' && head[headLen - 2] == '\r'
                            && head[headLen - 3] == '\n' && head[headLen - 4] == '\r') {
                        end = pos;
                        break;
                    }
                }
                if (end < 0) {
                    // 头还没结束：本次读事件已消费完，继续读下一段
                    continue;
                }
                if (!validateHead(client, head, headLen, clientOut)) {
                    throw new IOException("非法或不被支持的请求头");
                }
                // 路径改写：代理不跑过滤器链，这里按节点上的 request-rewrite 配置就地改请求行
                byte[] rewrittenHead = applyRewrite(head, headLen);
                if (rewrittenHead != head) {
                    head = rewrittenHead;
                    headLen = head.length;
                }
                if (headLen >= outBuf.length) {
                    if (outLen > 0) {
                        backOut.write(outBuf, 0, outLen);
                        outLen = 0;
                    }
                    backOut.write(head, 0, headLen);
                } else if (outLen + headLen > outBuf.length) {
                    backOut.write(outBuf, 0, outLen);
                    System.arraycopy(head, 0, outBuf, 0, headLen);
                    outLen = headLen;
                } else {
                    System.arraycopy(head, 0, outBuf, outLen, headLen);
                    outLen += headLen;
                }
                bodyLeft = parseContentLength(head, headLen);
                headLen = 0;
                inHead = bodyLeft == 0;
            }
            if (outLen > 0) {
                backOut.write(outBuf, 0, outLen);
            }
            backOut.flush();
        }
    }

    /**
     * 请求头安全判定（请求行合法、无 chunked 体、声明体不超限）。
     *
     * @param head      头字节（含末尾空行）
     * @param headLen   头长度
     * @param clientOut 客户端输出
     * @return true 表示可以转发；false 表示非法（已按需要回 400）
     * @throws IOException 回写失败
     */
    private boolean validateHead(Socket client, byte[] head, int headLen, OutputStream clientOut)
            throws IOException {
        // 请求行校验（与旧 split(" ") 口径一致）：须有 \r\n，且第一个空格后到行尾
        // 至少还有一个非空格字符（split 会丢弃尾部空串，"GET " 只有一个 token）
        int crlf = indexOfCrlf(head, headLen);
        if (crlf <= 0) {
            return false;
        }
        int sp1 = indexOf(head, crlf, ' ', 0);
        if (sp1 < 0) {
            return false;
        }
        boolean hasSecondToken = false;
        for (int i = sp1 + 1; i < crlf; i++) {
            if (head[i] != ' ') {
                hasSecondToken = true;
                break;
            }
        }
        if (!hasSecondToken) {
            return false;
        }
        if (headerHasToken(head, headLen, H_TRANSFER_ENCODING, "chunked")) {
            // 按 CL 转发却透传 chunked = CL.TE 请求走私；宁可明确拒绝
            respondAndClose(client, clientOut, 400, "Bad Request: chunked request body unsupported");
            throw new IOException("chunked 请求体不支持");
        }
        if (parseContentLength(head, headLen) > MAX_DECLARED_BODY) {
            respondAndClose(client, clientOut, 413, "Payload Too Large");
            throw new IOException("声明体过大");
        }
        return true;
    }

    /**
     * 把一段字节追加到聚合缓冲（不做溢出处理，调用方保证不会溢出）。
     *
     * @param outBuf 聚合缓冲
     * @param outLen 当前长度
     * @param src    源数组
     * @param off    源起点
     * @param len    长度
     * @return 追加后的长度
     */
    private static int append(byte[] outBuf, int outLen, byte[] src, int off, int len) {
        System.arraycopy(src, off, outBuf, outLen, len);
        return outLen + len;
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
     * ASCII 字符串转字节（仅用于头名常量）。
     *
     * @param s ASCII 字符串
     * @return 字节数组
     */
    private static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) s.charAt(i);
        }
        return b;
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
