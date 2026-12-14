package com.chua.common.support.network.com;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 串口代理（ComProxy）传输配置与帧契约常量。
 *
 * <p>数据面与既有串口终端一致：二进制帧 = 串口原始字节，文本帧 = JSON 控制
 * （{@code c} 为命令/事件名）。代理不解释串口参数，只做转发、角色鉴权与审批中继。</p>
 *
 * <ul>
 *   <li>Agent（PC 侧 {@code ComAgent}，持有 jSerialComm 串口）以
 *       {@code /agent?token=...} 角色接入，token 与节点 config 一致；</li>
 *   <li>Client（浏览器 {@code ComClient}）以 {@code /client?nodeId=...} 角色接入，
 *       不需要 Agent 令牌，靠节点生命周期与浏览器登录态保护；</li>
 *   <li>Agent 必须周期回 {@code {"c":"ping"}} 维持在线，超过 {@link #DEFAULT_AGENT_TIMEOUT_MS}
 *       未回视为离线，代理向 Client 发 {@code agent_offline} 并拒绝新 Client。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class ComProxyConfig {

    /**
     * 默认监听端口（服务管理节点缺省值）。
     */
    public static final int DEFAULT_PORT = 19091;

    /**
     * 默认监听主机。
     */
    public static final String DEFAULT_HOST = "0.0.0.0";

    /**
     * Agent 心跳超时缺省值（毫秒）。
     */
    public static final long DEFAULT_AGENT_TIMEOUT_MS = 30_000L;

    /**
     * 审批等待超时（毫秒）：超过则服务端按 deny 结算并回执照会。
     */
    public static final long APPROVAL_TIMEOUT_MS = 60_000L;

    /**
     * Client 票据有效期（毫秒）：管理端签发后 120s 内有效，用后不复用校验靠签名+过期。
     */
    public static final long CLIENT_TICKET_TTL_MS = 120_000L;

    /**
     * 单 Client 出站队列帧数上限：慢客户端超限时丢弃最旧待发帧并计数，
     * 不阻塞串口读泵与其他 Client（控制帧不进此队列）。
     */
    public static final int DEFAULT_CLIENT_QUEUE_FRAMES = 256;

    /**
     * 单 Client 出站队列字节上限（4 MiB）。
     */
    public static final int DEFAULT_CLIENT_QUEUE_BYTES = 4 * 1024 * 1024;

    /**
     * Agent 接入路径前缀。
     */
    public static final String AGENT_PATH = "/agent";

    /**
     * Client 接入路径前缀。
     */
    public static final String CLIENT_PATH = "/client";

    /**
     * 监听主机
     */
    private String host = DEFAULT_HOST;

    /**
     * 监听端口
     */
    private int port = DEFAULT_PORT;

    /**
     * Agent 共享认证令牌（节点 config.token，必填非空）。
     */
    private String token = "";

    /**
     * Agent 心跳超时（毫秒），&lt;=0 回落默认。
     */
    private long agentTimeoutMs = DEFAULT_AGENT_TIMEOUT_MS;

    /**
     * 节点标识（服务管理落库 id，票据签名用；独立构造时 0）。
     */
    private long nodeId = 0;

    /**
     * 单 Client 出站队列帧数上限（&lt;=0 回落默认）。
     */
    private int clientQueueFrames = DEFAULT_CLIENT_QUEUE_FRAMES;

    /**
     * 单 Client 出站队列字节上限（&lt;=0 回落默认）。
     */
    private int clientQueueBytes = DEFAULT_CLIENT_QUEUE_BYTES;

    /**
     * 创建配置构建器。
     *
     * @return 构建器
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 创建默认配置。
     *
     * @return 默认配置
     */
    public static ComProxyConfig defaults() {
        return builder().build();
    }

    /**
     * 获取监听主机。
     *
     * @return 主机
     */
    public String getHost() {
        return host;
    }

    /**
     * 获取监听端口。
     *
     * @return 端口
     */
    public int getPort() {
        return port;
    }

    /**
     * 获取 Agent 认证令牌。
     *
     * @return 令牌（可能为空，空时代理拒绝一切 Agent 接入）
     */
    public String getToken() {
        return token;
    }

    /**
     * 获取 Agent 心跳超时（毫秒，已兜底）。
     *
     * @return 超时毫秒
     */
    public long getAgentTimeoutMs() {
        return agentTimeoutMs > 0 ? agentTimeoutMs : DEFAULT_AGENT_TIMEOUT_MS;
    }

    /**
     * 获取节点标识。
     *
     * @return 节点标识
     */
    public long getNodeId() {
        return nodeId;
    }

    /**
     * 获取单 Client 出站队列帧数上限（已兜底）。
     *
     * @return 帧数上限
     */
    public int getClientQueueFrames() {
        return clientQueueFrames > 0 ? clientQueueFrames : DEFAULT_CLIENT_QUEUE_FRAMES;
    }

    /**
     * 获取单 Client 出站队列字节上限（已兜底）。
     *
     * @return 字节上限
     */
    public int getClientQueueBytes() {
        return clientQueueBytes > 0 ? clientQueueBytes : DEFAULT_CLIENT_QUEUE_BYTES;
    }

    /**
     * 获取 Client 票据签名密钥：优先 Agent token（com-proxy），回落节点标识派生串。
     *
     * @return 密钥
     */
    public String getTicketSecret() {
        if (!isBlankToken()) {
            return token;
        }
        return "com-proxy:" + nodeId;
    }

    /**
     * 是否未配置任意 Agent 令牌。
     *
     * @return 未配置返回 true（代理将拒绝一切 Agent 接入）
     */
    public boolean isBlankToken() {
        return token == null || token.isBlank();
    }

    /**
     * 常量时间比较令牌，避免计时侧信道。
     *
     * @param expected 期望令牌
     * @param actual   客户端提交
     * @return 一致返回 true
     */
    public static boolean tokenMatches(String expected, String actual) {
        if (expected == null || expected.isBlank() || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 配置构建器。
     */
    public static class Builder {

        /**
         * 正在构建的配置
         */
        private final ComProxyConfig config = new ComProxyConfig();

        /**
         * 设置监听主机。
         *
         * @param host 主机
         * @return 构建器
         */
        public Builder host(String host) {
            config.host = host;
            return this;
        }

        /**
         * 设置监听端口。
         *
         * @param port 端口
         * @return 构建器
         */
        public Builder port(int port) {
            config.port = port;
            return this;
        }

        /**
         * 设置 Agent 认证令牌。
         *
         * @param token 令牌
         * @return 构建器
         */
        public Builder token(String token) {
            config.token = token == null ? "" : token;
            return this;
        }

        /**
         * 设置 Agent 心跳超时。
         *
         * @param agentTimeoutMs 超时毫秒
         * @return 构建器
         */
        public Builder agentTimeoutMs(long agentTimeoutMs) {
            config.agentTimeoutMs = agentTimeoutMs;
            return this;
        }

        /**
         * 设置节点标识（票据签名用）。
         *
         * @param nodeId 节点标识
         * @return 构建器
         */
        public Builder nodeId(long nodeId) {
            config.nodeId = nodeId;
            return this;
        }

        /**
         * 设置单 Client 出站队列帧数上限。
         *
         * @param clientQueueFrames 帧数上限
         * @return 构建器
         */
        public Builder clientQueueFrames(int clientQueueFrames) {
            config.clientQueueFrames = clientQueueFrames;
            return this;
        }

        /**
         * 设置单 Client 出站队列字节上限。
         *
         * @param clientQueueBytes 字节上限
         * @return 构建器
         */
        public Builder clientQueueBytes(int clientQueueBytes) {
            config.clientQueueBytes = clientQueueBytes;
            return this;
        }

        /**
         * 构建配置。
         *
         * @return 配置
         */
        public ComProxyConfig build() {
            return config;
        }
    }
}
