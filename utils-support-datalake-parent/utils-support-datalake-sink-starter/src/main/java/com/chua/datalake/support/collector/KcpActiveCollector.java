package com.chua.datalake.support.collector;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.kcp.support.client.KcpClient;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * KCP 主动采集器：一问一答轮询（发请求、收响应、按行展开），与 TCP/UDP 同口径。
 *
 * <p>桥接 {@code utils-support-kcp-starter} 的 {@link KcpClient}：启动时不建连，
 * 首轮拉取时懒连接（KCP 无连接语义下建连即注册），长连接复用直至 {@code stop}；
 * 每轮经 {@code execute(topic, request)} 同步请求-响应，响应按行切分后交解析层
 * （未配 {@code parser} 走现行展开，像 JSON 才展开、否则包 {@code value}）。
 * KCP 是可靠有序的 UDP 传输，响应完整性由 KCP 层保证，不做应用层分片重组。</p>
 *
 * <pre>{@code
 * {"type":"kcp","kind":"active","sources":["plc-1"],"config":{
 *   "host":"192.168.1.10","port":19380,"topic":"data","request":"","timeout":5000,"clientId":"datalake-kcp"}}
 * }</pre>
 *
 * <p>缺省主题 {@code data}；{@code request} 缺省空串（KCP 侧以 {@code topic:} 帧发出，
 * 服务端按主题分发）。服务端用 {@code KcpServer}（SPI 名 {@code kcp}）时，
 * 本采集器经 {@code req/<topic>} 请求通道取响应，与其请求-响应口径一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("kcp")
public class KcpActiveCollector extends AbstractPollingCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "KCP";

    /**
     * 默认 KCP 端口（与 {@code KcpClient} 缺省一致）。
     */
    private static final int DEFAULT_PORT = 19380;

    private volatile String host = "127.0.0.1";

    private volatile int port = DEFAULT_PORT;

    private volatile String topic = "data";

    private volatile String request = "";

    private volatile int timeoutMillis = 5_000;

    private volatile String clientId = "datalake-kcp";

    private volatile KcpClient client;

    private final AtomicBoolean connecting = new AtomicBoolean(false);

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public KcpActiveCollector() {
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return port;
    }

    @Override
    void validateConfig() {
        if (blank(host)) {
            throw new IllegalStateException("KCP 采集器缺少 host 配置");
        }
        if (port <= 0) {
            throw new IllegalStateException("KCP 采集器端口非法: " + port);
        }
        if (blank(topic)) {
            throw new IllegalStateException("KCP 采集器缺少 topic 配置");
        }
    }

    @Override
    void applyConfig(Map<String, Object> config) {
        String text = textOf(config, "host");
        if (text != null) {
            host = text;
        }
        Integer value = intOf(config, "port");
        if (value != null && value > 0) {
            port = value;
        }
        text = textOf(config, "topic");
        if (text != null) {
            topic = text;
        }
        if (config.containsKey("request") && config.get("request") != null) {
            request = String.valueOf(config.get("request"));
        }
        value = intOf(config, "timeout");
        if (value == null) {
            value = intOf(config, "timeoutMillis");
        }
        if (value != null && value > 0) {
            timeoutMillis = value;
        }
        text = textOf(config, "clientId");
        if (text != null) {
            clientId = text;
        }
    }

    @Override
    Map<String, Object> extraStatus() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("host", host);
        extra.put("port", port);
        extra.put("topic", topic);
        extra.put("connected", client != null && client.isConnected());
        return extra;
    }

    @Override
    void onStopped() {
        KcpClient current = client;
        client = null;
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException ignored) {
                // 停止回调失败不打断主流程（基类已兜底）
            }
        }
    }

    @Override
    List<Map<String, Object>> fetch(Map<String, Object> context) throws Exception {
        KcpClient active = ensureConnected();
        String response = active.execute(topic, request, timeoutMillis);
        if (response == null || response.isBlank()) {
            return List.of();
        }
        List<String> lines = splitLines(response);
        // 解码归解析层：配了 parser 走 RowParser，未配走现行按行展开（行为不变）
        List<Map<String, Object>> parsed = parseLinesViaParser(lines, context);
        if (parsed != null) {
            return parsed;
        }
        List<Map<String, Object>> rows = new ArrayList<>(lines.size());
        for (String line : lines) {
            Map<String, Object> row = TcpActiveCollector.toRow(line);
            if (row != null) {
                rows.add(row);
            }
        }
        return rows;
    }

    /** 懒连接：首轮建连并注册，长连接复用；连接失效时下一轮重连（KCP 层负责注册握手）。 */
    private KcpClient ensureConnected() {
        KcpClient current = client;
        if (current != null && current.isConnected()) {
            return current;
        }
        synchronized (connecting) {
            current = client;
            if (current != null && current.isConnected()) {
                return current;
            }
            if (current != null) {
                try {
                    current.close();
                } catch (RuntimeException ignored) {
                }
                client = null;
            }
            String url = "kcp://" + host + ":" + port;
            KcpClient created = new KcpClient(clientId, url);
            created.connect();
            client = created;
            return created;
        }
    }

    private static List<String> splitLines(String response) {
        List<String> lines = new ArrayList<>();
        for (String part : response.split("\\r?\\n")) {
            if (!part.trim().isEmpty()) {
                lines.add(part);
            }
        }
        return lines;
    }
}
