package com.chua.datalake.support.collector;

import com.chua.common.support.spi.annotations.Spi;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * UDP 主动采集器：发一个请求报文，收单个响应报文并投递一行。
 *
 * <p>无连接协议下以「一问一答」为轮询单位：发送 {@code request}（缺省空报文），
 * 等待 {@code timeoutMillis} 内首个响应；超时按失败计数（fetch 抛异常由基类统一处理）。
 * 响应像 JSON 对象则展开，否则包成 {@code {"value": 原文}}。</p>
 *
 * <pre>{@code
 * {"type":"udp","kind":"active","sources":["meter-1"],"config":{
 *   "host":"192.168.1.10","port":9200,"request":"","timeout":2000}}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("udp")
public class UdpActiveCollector extends AbstractPollingCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "UDP";

    /**
     * 接收缓冲上限（字节）。
     */
    private static final int MAX_PACKET_BYTES = 64 * 1024;

    private volatile String host = "127.0.0.1";

    private volatile int port = 9200;

    private volatile String request = "";

    private volatile int timeoutMillis = 2_000;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public UdpActiveCollector() {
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
            throw new IllegalStateException("UDP 采集器缺少 host 配置");
        }
        if (port <= 0) {
            throw new IllegalStateException("UDP 采集器端口非法: " + port);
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
        value = intOf(config, "timeout");
        if (value == null) {
            value = intOf(config, "timeoutMillis");
        }
        if (value != null && value > 0) {
            timeoutMillis = value;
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
        byte[] sendBytes = request.getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(timeoutMillis);
            InetAddress address = InetAddress.getByName(host);
            socket.send(new DatagramPacket(sendBytes, sendBytes.length, address, port));
            byte[] buffer = new byte[MAX_PACKET_BYTES];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            byte[] payload = new byte[packet.getLength()];
            System.arraycopy(packet.getData(), packet.getOffset(), payload, 0, packet.getLength());
            // 解码归解析层：配了 parser 走 RowParser 整包解析，未配走现行单行展开（行为不变）
            List<Map<String, Object>> parsed = parseWholeViaParser(payload, context);
            if (parsed != null) {
                return parsed;
            }
            String text = new String(payload, StandardCharsets.UTF_8);
            Map<String, Object> row = TcpActiveCollector.toRow(text);
            return row == null ? List.of() : List.of(row);
        }
    }
}
