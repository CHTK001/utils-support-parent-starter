package com.chua.opcua.support;

/**
 * OPC UA 连接配置。
 *
 * <p>只支持 SecurityPolicy=None 的端点（不启用加密与签名）：本模块定位是内网采集，
 * 需要加密/证书链的部署应使用外部 OPC UA 网关或后续单独实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class OpcUaSetting {

    /**
     * 缺省超时（毫秒）
     */
    public static final int DEFAULT_TIMEOUT = 5_000;

    private String endpoint = "opc.tcp://127.0.0.1:4840";

    private int timeout = DEFAULT_TIMEOUT;

    private String username;

    private String password;

    /**
     * 创建指定端点的配置。
     *
     * @param endpoint 端点 URL（{@code opc.tcp://host:port}）
     * @return 配置
     */
    public static OpcUaSetting of(String endpoint) {
        return new OpcUaSetting().setEndpoint(endpoint);
    }

    /**
     * 获取端点。
     *
     * @return 端点 URL
     */
    public String getEndpoint() {
        return endpoint;
    }

    /**
     * 设置端点。
     *
     * @param endpoint 端点 URL
     * @return 当前配置
     */
    public OpcUaSetting setEndpoint(String endpoint) {
        this.endpoint = endpoint;
        return this;
    }

    /**
     * 获取超时。
     *
     * @return 超时（毫秒）
     */
    public int getTimeout() {
        return timeout;
    }

    /**
     * 设置超时。
     *
     * @param timeout 超时（毫秒，必须 > 0）
     * @return 当前配置
     */
    public OpcUaSetting setTimeout(int timeout) {
        this.timeout = timeout;
        return this;
    }

    /**
     * 获取用户名。
     *
     * @return 用户名，可为 null（匿名）
     */
    public String getUsername() {
        return username;
    }

    /**
     * 设置用户名（与口令同时提供才启用用户名认证）。
     *
     * @param username 用户名
     * @return 当前配置
     */
    public OpcUaSetting setUsername(String username) {
        this.username = username;
        return this;
    }

    /**
     * 获取口令。
     *
     * @return 口令
     */
    public String getPassword() {
        return password;
    }

    /**
     * 设置口令。
     *
     * @param password 口令
     * @return 当前配置
     */
    public OpcUaSetting setPassword(String password) {
        this.password = password;
        return this;
    }

    /**
     * 是否使用用户名口令认证。
     *
     * @return true 表示启用
     */
    public boolean hasCredentials() {
        return username != null && !username.isBlank() && password != null;
    }

    /**
     * 校验配置。
     */
    public void validate() {
        if (endpoint == null || !endpoint.trim().startsWith("opc.tcp://")) {
            throw new IllegalArgumentException("OPC UA 端点必须以 opc.tcp:// 开头: " + endpoint);
        }
        if (timeout <= 0) {
            throw new IllegalArgumentException("OPC UA 超时非法: " + timeout);
        }
    }
}
