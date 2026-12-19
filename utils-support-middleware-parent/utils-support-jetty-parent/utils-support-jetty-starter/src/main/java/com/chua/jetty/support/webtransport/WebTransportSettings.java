package com.chua.jetty.support.webtransport;

import com.chua.common.support.network.server.ServerSetting;
import lombok.Data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * WebTransport 服务端配置。
 *
 * <p>配置来源：{@link ServerSetting} 的 host/port 作为监听地址与默认 UDP 端口，
 * 其余项从系统属性 {@code plugin.webtransport.*} 读取（与其它 starter 的 {@code plugin.*} 口径一致）。</p>
 *
 * <p>可用属性：
 * <ul>
 *   <li>{@code plugin.webtransport.cert} — PEM 证书链路径（HTTP/3 强制 TLS）</li>
 *   <li>{@code plugin.webtransport.key} — PEM 私钥路径</li>
 *   <li>{@code plugin.webtransport.sidecar} — HTTP/3 引擎命令（如 {@code python C:\wt\sidecar.py}）</li>
 *   <li>{@code plugin.webtransport.bridge-port} — 本地回环桥端口（0 = 自动分配）</li>
 *   <li>{@code plugin.webtransport.origins} — 允许的 Origin，逗号分隔</li>
 *   <li>{@code plugin.webtransport.start-timeout} — 等待引擎就绪的毫秒数</li>
 *   <li>{@code plugin.webtransport.max-sessions} — 并发会话上限</li>
 *   <li>{@code plugin.webtransport.self-signed} — 让引擎使用自签证书（仅开发/验收，生产必须给 cert/key）</li>
 *   <li>{@code plugin.webtransport.url} — 客户端模式目标地址（{@code https://host:port}）</li>
 *   <li>{@code plugin.webtransport.insecure} — 客户端模式关闭证书校验（仅开发/验收）</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Data
public class WebTransportSettings {

    /**
     * 系统属性前缀
     */
    public static final String PREFIX = "plugin.webtransport.";

    /**
     * 引擎命令分隔符（空白）
     */
    private static final String COMMAND_DELIMITER = "\\s+";

    /**
     * 监听地址
     */
    private String host = "0.0.0.0";

    /**
     * 监听 UDP 端口（HTTP/3 走 UDP）
     */
    private int port = 4433;

    /**
     * PEM 证书链路径
     */
    private String certPath;

    /**
     * PEM 私钥路径
     */
    private String keyPath;

    /**
     * 允许的 Origin 列表（空表示不限制，适配开发环境）
     */
    private List<String> allowedOrigins = new ArrayList<>();

    /**
     * HTTP/3 引擎启动命令（必须非空，否则启动失败）
     */
    private List<String> sidecarCommand = new ArrayList<>();

    /**
     * 本地回环桥端口（0 = 自动分配）
     */
    private int bridgePort;

    /**
     * 等待引擎就绪的超时（毫秒）
     */
    private long startTimeoutMillis = 15_000L;

    /**
     * 是否让引擎使用自签证书（仅开发/验收；生产必须给 cert/key）
     */
    private boolean selfSigned;

    /**
     * 客户端模式目标地址（`https://host:port`）
     */
    private String remoteUrl;

    /**
     * 客户端模式是否关闭证书校验（仅开发/验收）
     */
    private boolean insecure;

    /**
     * 并发会话上限（只做准入判断，不强制踢旧会话）
     */
    private int maxSessions = 1024;

    /**
     * 从 {@link ServerSetting} 与系统属性构建配置。
     *
     * @param setting 服务器通用配置（可为 null）
     * @return 配置实例
     */
    public static WebTransportSettings from(ServerSetting setting) {
        WebTransportSettings settings = new WebTransportSettings();
        if (setting != null) {
            if (setting.getHost() != null && !setting.getHost().isEmpty()) {
                settings.setHost(setting.getHost());
            }
            if (setting.getPort() > 0) {
                settings.setPort(setting.getPort());
            }
        }
        settings.setCertPath(property("cert", null));
        settings.setKeyPath(property("key", null));
        settings.setSidecarCommand(splitCommand(property("sidecar", null)));
        settings.setBridgePort(intProperty("bridge-port", 0));
        settings.setStartTimeoutMillis(intProperty("start-timeout", 15_000));
        settings.setMaxSessions(intProperty("max-sessions", 1024));
        settings.setSelfSigned(Boolean.parseBoolean(property("self-signed", "false")));
        settings.setRemoteUrl(property("url", null));
        settings.setInsecure(Boolean.parseBoolean(property("insecure", "false")));
        String origins = property("origins", null);
        if (origins != null && !origins.isEmpty()) {
            settings.setAllowedOrigins(Arrays.stream(origins.split(","))
                    .map(String::trim)
                    .filter(item -> !item.isEmpty())
                    .collect(Collectors.toList()));
        }
        return settings;
    }

    /**
     * 校验必填项。
     *
     * @throws IllegalStateException 缺少引擎命令或 TLS 材料时抛出（fail-closed）
     */
    public void validate() {
        if (sidecarCommand == null || sidecarCommand.isEmpty()) {
            throw new IllegalStateException("WebTransport 引擎未配置：请设置 -D" + PREFIX
                    + "sidecar=<可执行文件与参数>（HTTP/3 引擎以独立进程提供，Java 侧只做监管与桥接）");
        }
        if (!selfSigned && (isBlank(certPath) || isBlank(keyPath))) {
            throw new IllegalStateException("WebTransport 需要 TLS：请设置 -D" + PREFIX + "cert 与 -D" + PREFIX + "key（PEM 证书链与私钥），或显式 -D" + PREFIX + "self-signed=true 使用引擎自签证书（仅开发/验收）");
        }
    }

    /**
     * 校验客户端模式必填项。
     *
     * @throws IllegalStateException 缺引擎命令或目标地址时抛出
     */
    public void validateClient() {
        if (sidecarCommand == null || sidecarCommand.isEmpty()) {
            throw new IllegalStateException("WebTransport 客户端引擎未配置：请设置 -D" + PREFIX + "sidecar=<可执行文件>");
        }
        if (isBlank(remoteUrl)) {
            throw new IllegalStateException("WebTransport 客户端需要目标地址：请设置 -D" + PREFIX + "url=https://host:port");
        }
    }

    /**
     * 读取字符串属性。
     *
     * @param key          属性后缀
     * @param defaultValue 默认值
     * @return 属性值
     */
    private static String property(String key, String defaultValue) {
        String value = System.getProperty(PREFIX + key);
        return value == null || value.isEmpty() ? defaultValue : value;
    }

    /**
     * 读取整型属性。
     *
     * @param key          属性后缀
     * @param defaultValue 默认值
     * @return 属性值；非法数字回退默认值
     */
    private static int intProperty(String key, int defaultValue) {
        String value = property(key, null);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 按空白拆分引擎命令。
     *
     * <p>不支持参数内空格：需要带空格的路径请把引擎包成一个脚本/批处理再引用。</p>
     *
     * @param command 命令行
     * @return 拆分后的命令片段
     */
    private static List<String> splitCommand(String command) {
        if (command == null || command.isBlank()) {
            return new ArrayList<>();
        }
        return Arrays.stream(command.trim().split(COMMAND_DELIMITER))
                .filter(item -> !item.isEmpty())
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * 判断字符串是否为空。
     *
     * @param value 待判断值
     * @return 空或全空白返回 true
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
