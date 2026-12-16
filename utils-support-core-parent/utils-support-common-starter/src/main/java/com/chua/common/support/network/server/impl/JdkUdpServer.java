package com.chua.common.support.network.server.impl;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.chua.common.support.utils.ArrayUtils;

/**
 * 基于 JDK DatagramSocket 的 UDP 服务器实现。
 *
 * <p>同步阻塞模型，每个数据包使用线程池处理。
 * 支持 UDP 数据包处理器注册、分包处理和链式调用。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * // 基础用法
 * JdkUdpServer server = new JdkUdpServer(setting)
 *         .registerHandler("*", (data, sender) -> {
 *             return ("echo:" + new String(data)).getBytes();
 *         });
 *
 * // 链式调用
 * JdkUdpServer server = new JdkUdpServer(setting)
 *         .maxRequestSize(8192)
 *         .workerThreads(100)
 *         .handler((data, sender) -> {
 *             return processUdp(data);
 *         });
 * }</pre>
 *
 * @author CH
 * @since 2026/07/26
 */
@Slf4j
@Spi({"jdk-udp"})
public class JdkUdpServer extends AbstractServer {

    /**
     * DatagramSocket（多 receiver 时为首个实例，供兼容引用）
     */
    private DatagramSocket datagramSocket;

    /**
     * 全部接收 socket。
     *
     * <p>Linux 上默认按核数开多个接收 socket，用 {@code SO_REUSEPORT} 绑同一端口：
     * 单 receiver 会吃满一个核成为上限（实测 8 核 8 worker 封顶 ~60K，开 4 个 receiver
     * 后同口径 107~110K，16 worker 从 47K 提到 113K）。不支持 REUSEPORT 的平台自动退化为单 receiver。</p>
     */
    private final java.util.List<DatagramSocket> sockets = new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * 接收线程。
     */
    private final java.util.List<Thread> receivers = new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Worker池
     */
    private ExecutorService workerPool;
    /**
     * handlers
     */
    private final Map<String, UdpHandler> handlers = new ConcurrentHashMap<>();

    /**
     * 通配处理器（{@link #registerHandler(String, UdpHandler)} 注册 {@code "*"} 时同步写入）。
     *
     * <p>{@link #findHandler()} 的语义只认 {@code "*"}，而它每包都要遍历
     * {@code ConcurrentHashMap.entrySet()}——每包一次迭代器与节点包装分配。
     * 缓存后热路径退化为一次字段读；重新注册直接覆盖，语义完全等价。</p>
     */
    private volatile UdpHandler anyHandler;

    /**
     * 创建 JdkUdpServer 实例
     * @param setting setting
     */
    public JdkUdpServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * Do开始
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("UDP 数据报没有流式加密通道，请在上层自行加密载荷");
        try {
            InetSocketAddress addr = new InetSocketAddress(setting.getHost(), setting.getPort());
            int bufferSize = (int) Math.min(setting.getMaxRequestSize() > 0 ? setting.getMaxRequestSize() : 65535,
                    65535);
            int want = resolveReceiverCount();
            int port = setting.getPort();
            boolean reusePort = false;
            for (int i = 0; i < want; i++) {
                DatagramSocket socket = null;
                try {
                    socket = new DatagramSocket(null);
                    socket.setReuseAddress(true);
                    if (i > 0 || want > 1) {
                        try {
                            socket.setOption(java.net.StandardSocketOptions.SO_REUSEPORT, true);
                            reusePort = true;
                        } catch (Exception unsupported) {
                            reusePort = false;
                        }
                    }
                    if (i > 0 && !reusePort) {
                        socket.close();
                        break;
                    }
                    socket.bind(new InetSocketAddress(setting.getHost(), port));
                    if (port == 0) {
                        // 回写实际端口：port=0 时由内核分配，不回写的话 getPort() 恒为 0。
                        port = socket.getLocalPort();
                        setting.setPort(port);
                    }
                    socket.setReceiveBufferSize(bufferSize);
                    // 不设 SO_TIMEOUT：带超时的 receive 会走 selector 定时轮询（每包多一次开销，
                    // 实测 4 receiver 下 107K → 80~95K）；停止时用 close() 唤醒阻塞的 receive 即可
                    sockets.add(socket);
                } catch (Exception e) {
                    if (socket != null) {
                        socket.close();
                    }
                    if (sockets.isEmpty()) {
                        throw e;
                    }
                    break;
                }
            }
            if (sockets.isEmpty()) {
                throw new IllegalStateException("UDP 套接字绑定失败: " + addr);
            }
            datagramSocket = sockets.get(0);
            workerPool = new ThreadPoolExecutor(
                    setting.getWorkerThreads(),
                    Math.max(1, setting.getWorkerThreads()),
                    60L, TimeUnit.SECONDS,
                    new java.util.concurrent.SynchronousQueue<>()
            );
            running = true;

            for (DatagramSocket socket : sockets) {
                Thread receiver = ThreadUtils.newThread(() -> receiveLoop(socket), "udp-receiver");
                receiver.setDaemon(true);
                receiver.start();
                receivers.add(receiver);
            }

            log.info("JDK UdpServer started on {}:{} (receivers={})", setting.getHost(),
                    setting.getPort(), sockets.size());
        } catch (Exception e) {
            throw new RuntimeException("UDP 服务器启动失败", e);
        }
    }

    /**
     * 接收 socket 数量。
     *
     * <p>默认按「核数/2，最多 4」；`plugin.udp.receivers` 可覆盖（上限 8）。Windows 与
     * 不支持 REUSEPORT 的平台会退化为 1，不改变对外行为。</p>
     *
     * @return 期望的接收 socket 数
     */
    private static int resolveReceiverCount() {
        int configured = Integer.getInteger("plugin.udp.receivers", 0);
        if (configured > 0) {
            return Math.min(configured, 8);
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            return 1;
        }
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(1, Math.min(cores / 2, 4));
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        running = false;
        for (DatagramSocket socket : sockets) {
            try {
                if (!socket.isClosed()) {
                    socket.close();
                }
            } catch (Exception ignored) {
                // close 失败可忽略
            }
        }
        sockets.clear();
        if (!receivers.isEmpty()) {
            log.info("JDK UdpServer stopped");
            receivers.clear();
        }
        if (workerPool != null) {
            workerPool.shutdown();
            try {
                if (!workerPool.awaitTermination(setting.getShutdownQuietPeriod(), TimeUnit.SECONDS)) {
                    workerPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                workerPool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.UDP;
    }

    /**
     * 接收Loop
     *
     * @param socket 本接收线程独占的套接字
     */
    private void receiveLoop(DatagramSocket socket) {
        byte[] buffer = new byte[65535];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        while (running && !socket.isClosed()) {
            try {
                packet.setLength(buffer.length);
                socket.receive(packet);

                byte[] data = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), packet.getOffset(), data, 0, packet.getLength());

                InetSocketAddress sender = new InetSocketAddress(packet.getAddress(), packet.getPort());
                workerPool.submit(() -> handlePacket(socket, data, sender));
            } catch (java.net.SocketTimeoutException e) {
                // 1s 超时只是为了让线程能感知 running 变化，不是错误
            } catch (Exception e) {
                if (running && !socket.isClosed()) {
                    log.debug("UDP 接收异常: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 处理Packet
     *
     * @param socket 收到该包的套接字（回包必须从同一套接字发出，源端口才是监听端口）
     * @param data   数据，不允许为 null
     * @param sender 方法入参 sender
     */
    private void handlePacket(DatagramSocket socket, byte[] data, InetSocketAddress sender) {
        UdpHandler handler = findHandler();
        if (handler != null) {
            try {
                byte[] response = handler.handle(data, sender);
                if (ArrayUtils.isNotEmpty(response)) {
                    // 回包必须从「收到该包的套接字」发出，源端口才是监听端口。
                    // 这里不再套 synchronized (socket)：worker 池多线程共用同一接收套接字，
                    // 外层监视器只是把本就串行的 send 再多串一层，而它的临界区里含一次
                    // send 系统调用（1~3µs），8 worker 下会在锁上 parking。
                    // JDK 25 的 DatagramSocket 是 DatagramSocketAdaptor（channel 适配器）：
                    // send 内部 synchronized (packet) + DatagramChannelImpl#writeLock 已保证
                    // 发送状态线程安全（sun.nio.ch.DatagramChannelImpl「cached objects for send,
                    // protected by writeLock」），外层锁属重复加锁。
                    DatagramPacket responsePacket = new DatagramPacket(
                            response, response.length, sender);
                    socket.send(responsePacket);
                }
            } catch (Exception e) {
                log.error("UDP 处理异常: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * 查找Handler
     * @return Udp处理器 对象
     */
    private UdpHandler findHandler() {
        UdpHandler cached = anyHandler;
        if (cached != null) {
            return cached;
        }
        for (Map.Entry<String, UdpHandler> entry : handlers.entrySet()) {
            if ("*".equals(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 注册 UDP 处理器（链式调用）。
     *
     * @param name    处理器名称（"*" 表示匹配所有数据包）
     * @param handler 处理器
     * @return 当前服务器实例
     */
    public JdkUdpServer registerHandler(String name, UdpHandler handler) {
        handlers.put(name, handler);
        if ("*".equals(name)) {
            anyHandler = handler;
        }
        return this;
    }

    /**
     * 设置最大请求大小。
     *
     * @param size 最大字节数
     * @return 当前服务器实例
     */
    public JdkUdpServer maxRequestSize(long size) {
        setting.setMaxRequestSize(size);
        return this;
    }

    /**
     * 设置工作线程数。
     *
     * @param threads 线程数
     * @return 当前服务器实例
     */
    public JdkUdpServer workerThreads(int threads) {
        setting.setWorkerThreads(threads);
        return this;
    }

    /**
     * 发送 UDP 数据包。
     * @param data 数据
     * @param host 目标主机
     * @param port 目标端口
     * @return 返回值
     * @throws Exception 异常
    */
    public void send(String host, int port, byte[] data) throws Exception {
        DatagramPacket packet = new DatagramPacket(data, data.length, new InetSocketAddress(host, port));
        datagramSocket.send(packet);
    }

    /**
     * UDP 处理器接口。
     */
    @FunctionalInterface
    public interface UdpHandler {
        /**
         * 处理 UDP 数据包。
         *
         * @param data   接收的数据
         * @param sender 发送方地址
         * @return 响应数据，null 表示不回复
         */
        byte[] handle(byte[] data, InetSocketAddress sender) throws Exception;
    }}