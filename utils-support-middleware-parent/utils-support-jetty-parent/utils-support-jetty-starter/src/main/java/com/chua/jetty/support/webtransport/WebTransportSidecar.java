package com.chua.jetty.support.webtransport;

import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * HTTP/3 引擎（侧车）进程监管器。
 *
 * <p>Jetty 12.1 的 HTTP/3 模块只有 control/push/qpack 三类单向流，
 * 没有 WebTransport 的流类型与数据报，因此 WT 引擎必须以独立进程提供。
 * 本类只负责：拼装环境变量、启动进程、等待 {@code READY <port>}、进程退出时回收。</p>
 *
 * <p>环境变量契约（引擎实现方读取）：
 * <ul>
 *   <li>{@code WT_LISTEN_HOST} / {@code WT_LISTEN_PORT} — 监听地址与 UDP 端口</li>
 *   <li>{@code WT_CERT} / {@code WT_KEY} — PEM 证书链与私钥</li>
 *   <li>{@code WT_BRIDGE_PORT} — 回环桥端口（引擎主动连 {@code 127.0.0.1} 该端口）</li>
 *   <li>{@code WT_ORIGINS} — 允许的 Origin（逗号分隔，空表示不限制）</li>
 * </ul>
 * 引擎就绪后必须向 stdout 打印一行 {@code READY <实际UDP端口>}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class WebTransportSidecar implements AutoCloseable {

    /**
     * 就绪标记
     */
    private static final String READY_PREFIX = "READY";

    /**
     * 停止等待时间（毫秒）
     */
    private static final long STOP_WAIT_MILLIS = 2_000L;

    /**
     * 配置
     */
    private final WebTransportSettings settings;

    /**
     * 桥端口
     */
    private final int bridgePort;

    /**
     * 是否以客户端模式运行（连接远端 WebTransport 服务）
     */
    private final boolean clientMode;

    /**
     * 就绪信号
     */
    private final CountDownLatch ready = new CountDownLatch(1);

    /**
     * 引擎进程
     */
    private Process process;

    /**
     * 实际 UDP 端口
     */
    private volatile int listenPort;

    /**
     * 构造监管器。
     *
     * @param settings   配置
     * @param bridgePort 桥端口
     */
    public WebTransportSidecar(WebTransportSettings settings, int bridgePort) {
        this(settings, bridgePort, false);
    }

    /**
     * 构造监管器（指定模式）。
     *
     * @param settings   配置
     * @param bridgePort 桥端口
     * @param clientMode true = 客户端模式（连远端 WebTransport 服务）
     */
    public WebTransportSidecar(WebTransportSettings settings, int bridgePort, boolean clientMode) {
        this.settings = settings;
        this.bridgePort = bridgePort;
        this.clientMode = clientMode;
    }

    /**
     * 启动引擎并等待就绪。
     *
     * @throws IllegalStateException 配置缺失、进程启动失败、提前退出或就绪超时
     */
    public void start() {
        if (clientMode) {
            settings.validateClient();
        } else {
            settings.validate();
        }
        List<String> command = settings.getSidecarCommand();
        ProcessBuilder builder = new ProcessBuilder(command);
        Map<String, String> environment = builder.environment();
        environment.put("WT_LISTEN_HOST", settings.getHost());
        environment.put("WT_LISTEN_PORT", String.valueOf(settings.getPort()));
        environment.put("WT_CERT", settings.getCertPath() == null ? "" : settings.getCertPath());
        environment.put("WT_KEY", settings.getKeyPath() == null ? "" : settings.getKeyPath());
        environment.put("WT_BRIDGE_PORT", String.valueOf(bridgePort));
        environment.put("WT_ORIGINS", String.join(",", settings.getAllowedOrigins()));
        environment.put("WT_SELF_SIGNED", settings.isSelfSigned() ? "1" : "0");
        environment.put("WT_MODE", clientMode ? "client" : "server");
        environment.put("WT_REMOTE_URL", settings.getRemoteUrl() == null ? "" : settings.getRemoteUrl());
        environment.put("WT_INSECURE", settings.isInsecure() ? "1" : "0");

        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IllegalStateException("WebTransport 引擎启动失败: " + String.join(" ", command), e);
        }
        Thread.ofVirtual().name("webtransport-sidecar-stdout").start(this::pumpStdout);
        Thread.ofVirtual().name("webtransport-sidecar-stderr").start(this::pumpStderr);
        awaitReady();
    }

    /**
     * 获取实际 UDP 端口。
     *
     * @return 端口；未就绪返回 0
     */
    public int getListenPort() {
        return listenPort;
    }

    /**
     * 停止引擎进程。
     */
    @Override
    public void close() {
        Process current = process;
        process = null;
        if (current == null) {
            return;
        }
        current.destroy();
        try {
            if (!current.waitFor(STOP_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                current.destroyForcibly();
            }
        } catch (InterruptedException e) {
            current.destroyForcibly();
            Thread.currentThread().interrupt();
        }
        log.info("WebTransport 引擎已停止");
    }

    /**
     * 等待引擎打印就绪行。
     */
    private void awaitReady() {
        try {
            boolean ok = ready.await(settings.getStartTimeoutMillis(), TimeUnit.MILLISECONDS);
            if (!ok) {
                close();
                throw new IllegalStateException("WebTransport 引擎在 " + settings.getStartTimeoutMillis()
                        + " ms 内未就绪（未打印 READY）");
            }
        } catch (InterruptedException e) {
            close();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 WebTransport 引擎就绪被中断", e);
        }
        Process current = process;
        if (current != null && !current.isAlive()) {
            throw new IllegalStateException("WebTransport 引擎就绪后立即退出, exit=" + current.exitValue());
        }
    }

    /**
     * 泵出引擎标准输出，识别就绪行。
     */
    private void pumpStdout() {
        Process current = process;
        if (current == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.startsWith(READY_PREFIX)) {
                    listenPort = parsePort(trimmed);
                    ready.countDown();
                } else if (!trimmed.isEmpty()) {
                    log.info("[webtransport-engine] {}", trimmed);
                }
            }
        } catch (IOException e) {
            log.debug("WebTransport 引擎 stdout 读取结束: {}", e.getMessage());
        } finally {
            ready.countDown();
        }
    }

    /**
     * 泵出引擎错误输出。
     */
    private void pumpStderr() {
        Process current = process;
        if (current == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(current.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    log.warn("[webtransport-engine] {}", line);
                }
            }
        } catch (IOException e) {
            log.debug("WebTransport 引擎 stderr 读取结束: {}", e.getMessage());
        }
    }

    /**
     * 解析就绪行里的端口。
     *
     * @param line 形如 {@code READY 4433}
     * @return 端口；解析失败回退配置端口
     */
    private int parsePort(String line) {
        String[] parts = line.split("\\s+");
        if (parts.length > 1) {
            try {
                return Integer.parseInt(parts[1]);
            } catch (NumberFormatException ignored) {
                // 回退配置端口
            }
        }
        return settings.getPort();
    }
}
