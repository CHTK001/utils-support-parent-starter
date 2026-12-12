package com.chua.datalake.support.collector;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TCP 主动采集器：短连接发请求（可选）、按行读响应并逐行投递。
 *
 * <p>默认每次轮询新建连接，发送 {@code request}（缺省空行），
 * 按行读取直到对端关闭或达到 {@code maxLines}；每行像 JSON 对象则展开，
 * 否则包成 {@code {"value": 原文}}。长连接复用留待有真实设备口径时再加。</p>
 *
 * <pre>{@code
 * {"type":"tcp","kind":"active","sources":["plc-1"],"config":{
 *   "host":"192.168.1.10","port":9100,"request":"","connectTimeout":3000,"maxLines":1000}}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("tcp")
public class TcpActiveCollector extends AbstractPollingCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "TCP";

    private volatile String host = "127.0.0.1";

    private volatile int port = 9100;

    private volatile String request = "";

    private volatile int connectTimeoutMillis = 3_000;

    private volatile int maxLines = 1_000;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public TcpActiveCollector() {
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
            throw new IllegalStateException("TCP 采集器缺少 host 配置");
        }
        if (port <= 0) {
            throw new IllegalStateException("TCP 采集器端口非法: " + port);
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
        if (config.containsKey("request") && config.get("request") != null) {
            request = String.valueOf(config.get("request"));
        }
        value = intOf(config, "connectTimeout");
        if (value == null) {
            value = intOf(config, "connectTimeoutMillis");
        }
        if (value != null && value > 0) {
            connectTimeoutMillis = value;
        }
        value = intOf(config, "maxLines");
        if (value != null && value > 0) {
            maxLines = value;
        }
    }

    @Override
    Map<String, Object> extraStatus() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("host", host);
        extra.put("port", port);
        return extra;
    }

    @Override
    List<Map<String, Object>> fetch(Map<String, Object> context) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMillis);
            socket.setSoTimeout(connectTimeoutMillis);
            if (!request.isEmpty()) {
                socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
                socket.getOutputStream().flush();
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null && rows.size() < maxLines) {
                Map<String, Object> row = toRow(line);
                if (row != null) {
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /**
     * 一行文本转行：JSON 对象展开，否则包 value。
     *
     * @param line 原始行
     * @return 行数据，空行返回 null
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> toRow(String line) {
        if (line == null) {
            return null;
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = (Map<String, Object>) Json.fromJson(trimmed, Map.class);
                if (map != null) {
                    return new LinkedHashMap<>(map);
                }
            } catch (Throwable ignored) {
                // 按纯文本处理
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", line);
        return row;
    }
}
