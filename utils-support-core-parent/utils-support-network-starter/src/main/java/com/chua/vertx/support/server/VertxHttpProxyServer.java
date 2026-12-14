package com.chua.vertx.support.server;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.proxy.ProxyTargetResolver;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.spi.annotations.Spi;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetClientOptions;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.NetServerOptions;
import io.vertx.core.net.NetSocket;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 基于 Vert.x NetServer/NetClient 的 HTTP 反向代理（原始字节中继）。
 *
 * <p>与旧实现（{@code HttpClient} + {@code pipeTo}）的关键差异：这里只在连接开头
 * 增量解析一次请求头（取 Host 与 CONNECT 方法），随后把两个方向的字节直接透传，
 * 不再解析响应、不再逐请求构造 {@code HttpClientRequest}。JFR 实测旧实现每请求
 * 有 {@code PromiseImpl}/{@code Http1xHeaders}/{@code DefaultChannelPromise}/
 * {@code RequestOptions} 等一串分配，且要经过「前端 event loop → HttpClient →
 * 后端 → 回前端」多个回合，Java 侧仅 882 条 RUNNABLE 采样（线程大部分时间在等
 * 回合），参数调不动。</p>
 *
 * <p>逐跳头、Content-Length、chunked、101 升级、CONNECT 隧道一律由字节直通原样
 * 保留给对方，不再由本端重新分帧——这比旧实现更兼容，也不会出现
 * "You must not set the Content-Length header" 之类的框架限制。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("vertx-http-proxy")
public class VertxHttpProxyServer extends AbstractServer {

    /**
     * 请求头最大字节数。
     *
     * <p>与 {@code AioHttpProxyServer.HeadParser} 的 64 KB 上限保持一致：低于真实大
     * Cookie 场景会被误拒，高于此值则是每连接可被占用的直接内存。超出回 431 而不是
     * 静默断连——静默断连会让调用方误判为网络故障。</p>
     */
    private static final int MAX_HEAD_BYTES = 65536;
    /**
     * CONNECT 隧道的成功应答
     */
    private static final Buffer CONNECT_ESTABLISHED =
            Buffer.buffer("HTTP/1.1 200 Connection Established\r\n\r\n");
    /**
     * 后端不可达时的应答
     */
    private static final Buffer BAD_GATEWAY =
            Buffer.buffer("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    /**
     * 请求头超限时的应答（静默断连会让调用方误判为网络故障）
     */
    private static final Buffer HEADER_TOO_LARGE = Buffer.buffer(
            "HTTP/1.1 431 Request Header Fields Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    /**
     * 后端连接建立前允许暂存的客户端字节上限。
     *
     * <p>客户端可以在 connect 完成前持续发送（管线化或恶意灌包），不设上限时
     * {@code pending} 会无界增长——单连接即可耗光直接内存。</p>
     */
    private static final int MAX_PENDING_BYTES = 1 << 20;

    /**
     * 后端地址解析器
     */
    private final ProxyTargetResolver<InetSocketAddress> targetResolver;

    /**
     * Vertx
     */
    private Vertx vertx;
    /**
     * TCP 客户端（只建连，不做协议处理）
     */
    private NetClient netClient;
    /**
     * 共享同一端口的监听实例集合（单实例只用一个 event loop，需要多实例摊负载）
     */
    private final List<NetServer> servers = new CopyOnWriteArrayList<>();

    /**
     * 创建 vertxhttp代理服务端 实例
     * @param setting setting
     */
    public VertxHttpProxyServer(ServerSetting setting) {
        super(setting);
        this.targetResolver = remote -> null;
    }

    /**
     * 创建 vertxhttp代理服务端 实例
     * @param setting setting
     * @param targetResolver 代理Target解析器
     */
    public VertxHttpProxyServer(ServerSetting setting, ProxyTargetResolver<InetSocketAddress> targetResolver) {
        super(setting);
        this.targetResolver = targetResolver;
    }

    /**
     * 创建 vertxhttp代理服务端 实例
     * @param setting setting
     * @param backend inetSocket地址
     */
    public VertxHttpProxyServer(ServerSetting setting, InetSocketAddress backend) {
        super(setting);
        this.targetResolver = remote -> backend;
    }

    /**
     * 执行开始
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 代理按明文 CONNECT/转发设计，加密请让端点或下游自行处理");
        try {
            var opts = new VertxOptions()
                    .setEventLoopPoolSize(Math.max(Runtime.getRuntime().availableProcessors(), 2))
                    .setWorkerPoolSize(Math.max(setting.getWorkerThreads(),
                            Runtime.getRuntime().availableProcessors() * 4))
                    .setPreferNativeTransport(true);
            vertx = Vertx.vertx(opts);
            netClient = vertx.createNetClient(new NetClientOptions()
                    .setTcpNoDelay(setting.isTcpNoDelay())
                    .setTcpKeepAlive(true)
                    .setTcpFastOpen(true)
                    .setTcpQuickAck(true)
                    .setConnectTimeout(Math.max(1, setting.getReadTimeout())));
            var options = new NetServerOptions()
                    .setHost(setting.getHost())
                    .setPort(setting.getPort())
                    .setAcceptBacklog(Math.max(setting.getBacklog(), 2048))
                    .setReuseAddress(setting.isSoReuseAddr())
                    .setTcpNoDelay(setting.isTcpNoDelay())
                    .setReceiveBufferSize(setting.resolveSoRcvBuf(Math.max(setting.getBufferSize(), 16384)))
                    .setSendBufferSize(setting.resolveSoSndBuf(Math.max(setting.getBufferSize(), 16384)))
                    .setTcpQuickAck(true)
                    .setTcpFastOpen(true)
                    .setTcpKeepAlive(true);
            // 多实例共享监听：Vert.x 5 的单个 NetServer 只用一个 event loop，
            // 每个实例必须在独立线程里 runOnContext（非 Vert.x 线程按 threadId sticky 绑定）。
            int maxInstances = 8;
            int defaultInstances = Math.max(1,
                    Math.min(Runtime.getRuntime().availableProcessors(), maxInstances));
            int configuredInstances = Integer.getInteger("plugin.vertx.http.proxy.instances", 0);
            int instances = configuredInstances > 0 ? configuredInstances : defaultInstances;
            final int listenPort = setting.getPort();
            var latch = new CountDownLatch(instances);
            var failure = new AtomicReference<Throwable>();
            for (int i = 0; i < instances; i++) {
                Thread starter = new Thread(() -> vertx.runOnContext(ignored -> {
                    try {
                        NetServer one = vertx.createNetServer(options);
                        one.connectHandler(this::handleClient)
                                .listen(listenPort, setting.getHost())
                                .onComplete(ar -> {
                                    if (ar.succeeded()) {
                                        servers.add(one);
                                    } else {
                                        failure.compareAndSet(null, ar.cause());
                                    }
                                    latch.countDown();
                                });
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                        latch.countDown();
                    }
                }), "vertx-http-proxy-starter-" + i);
                starter.setDaemon(true);
                starter.start();
            }
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new RuntimeException("Vertx HttpProxyServer 监听启动超时");
            }
            if (failure.get() != null) {
                throw new RuntimeException("Vertx HttpProxyServer 监听失败: " + failure.get().getMessage(),
                        failure.get());
            }
            if (!servers.isEmpty()) {
                setting.setPort(servers.get(0).actualPort());
            }
            log.info("Vertx HttpProxyServer started on {}:{} (instances={}, raw-relay=true)",
                    setting.getHost(), setting.getPort(), servers.size());
        } catch (Exception e) {
            throw new RuntimeException("Vertx HttpProxyServer 启动失败", e);
        }
    }

    /**
     * 新客户端连接：交给一条中继处理。
     *
     * @param front 前端连接
     */
    private void handleClient(NetSocket front) {
        new Relay(front).start();
    }

    /**
     * 单条连接的中继：解析首个请求头 → 连后端 → 双向字节直通。
     */
    private final class Relay {

        /**
         * 前端连接
         */
        private final NetSocket front;
        /**
         * 请求头累积（解析完置 null）
         */
        private Buffer acc = Buffer.buffer(1024);
        /**
         * 后端连接（连上之前为 null）
         */
        private NetSocket back;
        /**
         * 头已解析完成
         */
        private boolean headParsed;
        /**
         * 后端未就绪期间收到的后续字节（管线化的体/下一请求）
         */
        private final ArrayDeque<Buffer> pending = new ArrayDeque<>();
        /**
         * 已关闭
         */
        private boolean closed;
        /**
         * 正在回写错误响应（等待写完再关；期间忽略后续数据）
         */
        private boolean closing;
        /**
         * 已扫描过的头结束位置（避免每来一小段都从 0 重扫成 O(n²)）
         */
        private int headScanFrom;
        /**
         * {@link #pending} 累计字节数
         */
        private int pendingBytes;

        Relay(NetSocket front) {
            this.front = front;
        }

        void start() {
            front.exceptionHandler(t -> closeBoth());
            front.closeHandler(v -> closeBoth());
            front.handler(this::onFrontData);
        }

        private void onFrontData(Buffer buf) {
            if (closed || closing) {
                return;
            }
            if (back != null) {
                back.write(buf);
                if (back.writeQueueFull()) {
                    front.pause();
                    back.drainHandler(v -> front.resume());
                }
                return;
            }
            if (headParsed) {
                pendingBytes += buf.length();
                if (pendingBytes > MAX_PENDING_BYTES) {
                    log.debug("vertx-http-proxy 后端未就绪期间积压超过 {} 字节，断开", MAX_PENDING_BYTES);
                    closeBoth();
                    return;
                }
                pending.add(buf);
                return;
            }
            acc.appendBuffer(buf);
            int idx = indexOfHeadEnd(acc, headScanFrom);
            if (idx < 0) {
                // 下次只从可能构成 \r\n\r\n 起点处继续扫，已扫过的字节不再重复比较
                headScanFrom = Math.max(0, acc.length() - 3);
                if (acc.length() > MAX_HEAD_BYTES) {
                    log.debug("vertx-http-proxy 请求头超过 {} 字节，回 431 并断开", MAX_HEAD_BYTES);
                    rejectWith(HEADER_TOO_LARGE);
                }
                return;
            }
            if (idx + 4 > MAX_HEAD_BYTES) {
                // 头一次性到达时（idx 已命中）上面那个分支不会触发，必须单独判，
                // 否则「完整但超大」的头会绕过上限直接转发。
                log.debug("vertx-http-proxy 请求头 {} 字节超过上限 {}，回 431 并断开", idx + 4, MAX_HEAD_BYTES);
                rejectWith(HEADER_TOO_LARGE);
                return;
            }
            headParsed = true;
            byte[] all = acc.getBytes();
            int headEnd = idx + 4;
            String head = new String(all, 0, headEnd, StandardCharsets.ISO_8859_1);
            Buffer extra = null;
            if (all.length > headEnd) {
                extra = Buffer.buffer(all.length - headEnd).appendBytes(all, headEnd, all.length - headEnd);
            }
            acc = null;
            connect(head, extra);
        }

        private void connect(String head, Buffer extra) {
            boolean tunnel = "CONNECT".equalsIgnoreCase(firstToken(head));
            InetSocketAddress target = resolveTarget(head);
            if (target == null) {
                log.debug("vertx-http-proxy 无法确定后端地址");
                reject();
                return;
            }
            netClient.connect(target.getPort(), target.getHostString())
                    .onSuccess(sock -> {
                        if (closed || closing) {
                            sock.close();
                            return;
                        }
                        back = sock;
                        if (tunnel) {
                            front.write(CONNECT_ESTABLISHED);
                        } else {
                            sock.write(Buffer.buffer(head.getBytes(StandardCharsets.ISO_8859_1)));
                        }
                        if (extra != null) {
                            sock.write(extra);
                        }
                        Buffer queued;
                        while ((queued = pending.poll()) != null) {
                            sock.write(queued);
                        }
                        pendingBytes = 0;
                        sock.exceptionHandler(t -> closeBoth());
                        sock.closeHandler(v -> closeBoth());
                        sock.handler(b -> {
                            front.write(b);
                            if (front.writeQueueFull()) {
                                sock.pause();
                                front.drainHandler(v -> sock.resume());
                            }
                        });
                    })
                    .onFailure(err -> {
                        log.debug("vertx-http-proxy 连接后端失败 {}:{} — {}", target.getHostString(),
                                target.getPort(), err.getMessage());
                        reject();
                    });
        }

        /**
         * 解析后端地址：优先解析器（可返回 null），其次请求头 Host。
         */
        private InetSocketAddress resolveTarget(String head) {
            try {
                Object remote = front.remoteAddress();
                InetSocketAddress resolved = targetResolver.resolve(
                        remote instanceof InetSocketAddress ? (InetSocketAddress) remote : null);
                if (resolved != null && resolved.getPort() > 0 && resolved.getHostString() != null) {
                    return resolved;
                }
            } catch (Exception e) {
                log.debug("vertx-http-proxy 解析器异常: {}", e.getMessage());
            }
            String host = headerValue(head, "host");
            if (host == null || host.isEmpty()) {
                return null;
            }
            String h = host.trim();
            int port = 80;
            int colon = h.lastIndexOf(':');
            if (colon > 0 && colon < h.length() - 1) {
                try {
                    port = Integer.parseInt(h.substring(colon + 1).trim());
                    h = h.substring(0, colon);
                } catch (NumberFormatException ignored) {
                    // IPv6 字面量等含冒号但非端口：保持原值
                }
            }
            if (h.startsWith("[") && h.endsWith("]")) {
                h = h.substring(1, h.length() - 1);
            }
            // 必须是 unresolved：InetSocketAddress(String,int) 会在**当前 event loop 线程**
            // 同步做 DNS（阻塞整个 loop），而 NetClient.connect(port,host) 本身是异步解析。
            return InetSocketAddress.createUnresolved(h, port);
        }

        /**
         * 后端不可达/无法路由：回 502 后关闭；已开始转发则直接关闭。
         */
        private void reject() {
            rejectWith(BAD_GATEWAY);
        }

        /**
         * 回写一个错误响应后关闭（只做一次；写失败也要关）。
         *
         * @param resp 错误响应
         */
        private void rejectWith(Buffer resp) {
            if (closed || closing) {
                return;
            }
            closing = true;
            pending.clear();
            pendingBytes = 0;
            acc = null;
            front.write(resp).onComplete(x -> closeBoth());
        }

        private void closeBoth() {
            if (closed) {
                return;
            }
            closed = true;
            pending.clear();
            try {
                front.close();
            } catch (Exception ignored) {
            }
            if (back != null) {
                try {
                    back.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * 找请求头结束位置（{@code \r\n\r\n}），未找到返回 -1。
     *
     * @param buf  待扫描缓冲
     * @param from 起始下标（此前已扫过，可跳过；内部会回退 3 字节以覆盖边界上的候选起点）
     * @return {@code \r} 的下标；未找到返回 -1
     */
    private static int indexOfHeadEnd(Buffer buf, int from) {
        int limit = buf.length() - 3;
        int start = Math.max(0, from - 3);
        for (int i = start; i < limit; i++) {
            if (buf.getByte(i) == '\r' && buf.getByte(i + 1) == '\n'
                    && buf.getByte(i + 2) == '\r' && buf.getByte(i + 3) == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 取请求行的方法名。
     */
    private static String firstToken(String head) {
        int sp = head.indexOf(' ');
        return sp > 0 ? head.substring(0, sp) : head;
    }

    /**
     * 按名字取请求头（大小写不敏感），取不到返回 null。
     */
    private static String headerValue(String head, String name) {
        int p = head.indexOf("\r\n");
        if (p < 0) {
            return null;
        }
        String expected = name.toLowerCase();
        while (p + 2 < head.length()) {
            int start = p + 2;
            int end = head.indexOf("\r\n", start);
            if (end < 0 || end == start) {
                return null;
            }
            int colon = head.indexOf(':', start);
            if (colon > start && colon < end) {
                String key = head.substring(start, colon).trim().toLowerCase();
                if (key.equals(expected)) {
                    return head.substring(colon + 1, end).trim();
                }
            }
            p = end;
        }
        return null;
    }

    /**
     * 执行停止
     */
    @Override
    protected void doStop() {
        for (NetServer one : servers) {
            try {
                one.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭监听失败，已忽略: {}", e.getMessage());
            }
        }
        if (!servers.isEmpty()) {
            log.info("Vertx HttpProxyServer stopped (instances={})", servers.size());
            servers.clear();
        }
        if (netClient != null) {
            try {
                netClient.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭客户端失败，已忽略: {}", e.getMessage());
            }
        }
        if (vertx != null) {
            try {
                vertx.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 获取协议类型
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }
}
