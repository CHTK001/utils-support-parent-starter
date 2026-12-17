package com.chua.opcua.support;

import org.eclipse.milo.opcua.sdk.client.api.identity.UsernameProvider;
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.UInteger;
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * OPC UA 客户端：基于 Eclipse Milo，只连接 {@code SecurityPolicy=None} 的端点。
 *
 * <p>定位是内网采集：加密/签名端点需要证书保管与信任链管理，不在本模块范围内
 * （需要时请用外部 OPC UA 网关或自行扩展）。连接支持匿名与用户名口令两种身份，
 * 用户名口令在 None 策略下以明文传输，仅适用于受信内网。</p>
 *
 * <p>读能力：按 {@link NodeId} 读 Value 属性，单点 {@link #readValue(NodeId)} 与
 * 批量 {@link #readValues(List)}；状态码由调用方判断（异常的 Bad 状态码不抛异常，
 * 而是原样返回 {@link DataValue}，避免把设备侧的坏质量当成通信故障）。</p>
 *
 * <p>客户端不是线程安全的：同一个实例的 {@link #connect()} / {@link #close()} 不应并发，
 * 读取可以并发发起（内部是异步请求，本类只是等待结果）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class OpcUaClient implements AutoCloseable {

    /**
     * 读 Value 属性时的 maxAge（毫秒）：0 表示要求服务端返回缓存值。
     */
    public static final double DEFAULT_MAX_AGE = 0.0d;

    private final OpcUaSetting setting;

    private volatile org.eclipse.milo.opcua.sdk.client.OpcUaClient client;

    /**
     * 构造客户端（不连接）。
     *
     * @param setting 连接配置
     */
    public OpcUaClient(OpcUaSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("OPC UA 配置不能为空");
        }
        setting.validate();
        this.setting = setting;
    }

    /**
     * 建立会话：挑选 None 策略端点完成握手与身份认证。
     *
     * @throws Exception 连接、握手或认证失败
     */
    public synchronized void connect() throws Exception {
        if (isConnected()) {
            return;
        }
        org.eclipse.milo.opcua.sdk.client.OpcUaClient created =
                org.eclipse.milo.opcua.sdk.client.OpcUaClient.create(
                setting.getEndpoint(),
                endpoints -> {
                    Optional<org.eclipse.milo.opcua.stack.core.types.structured.EndpointDescription> none =
                            endpoints.stream()
                                    .filter(e -> SecurityPolicy.None.getUri().equals(e.getSecurityPolicyUri()))
                                    .findFirst();
                    return none.isPresent() ? none : endpoints.stream().findFirst();
                },
                builder -> {
                    builder.setConnectTimeout(UInteger.valueOf(setting.getTimeout()));
                    builder.setRequestTimeout(UInteger.valueOf(setting.getTimeout()));
                    if (setting.hasCredentials()) {
                        builder.setIdentityProvider(new UsernameProvider(
                                setting.getUsername(), setting.getPassword()));
                    }
                    return builder.build();
                });
        created.connect().get(setting.getTimeout(), TimeUnit.MILLISECONDS);
        this.client = created;
    }

    /**
     * 是否已建立会话。
     *
     * @return true 表示已连接
     */
    public boolean isConnected() {
        return client != null;
    }

    /**
     * 读单个节点的 Value 属性。
     *
     * @param nodeId 节点 ID（支持 {@code ns=2;s=xxx} 与 {@code ns=2;i=1} 解析）
     * @return 数据值（含状态码）
     * @throws Exception 通信失败
     */
    public DataValue readValue(String nodeId) throws Exception {
        return readValue(NodeId.parse(nodeId));
    }

    /**
     * 读单个节点的 Value 属性。
     *
     * @param nodeId 节点 ID
     * @return 数据值（含状态码）
     * @throws Exception 通信失败
     */
    public DataValue readValue(NodeId nodeId) throws Exception {
        requireConnected();
        CompletableFuture<DataValue> future =
                client.readValue(DEFAULT_MAX_AGE, TimestampsToReturn.Both, nodeId);
        return future.get(setting.getTimeout(), TimeUnit.MILLISECONDS);
    }

    /**
     * 批量读多个节点的 Value 属性（一次请求）。
     *
     * @param nodeIds 节点 ID 列表
     * @return 与入参等长的数据值列表
     * @throws Exception 通信失败
     */
    public List<DataValue> readValues(List<NodeId> nodeIds) throws Exception {
        requireConnected();
        if (nodeIds == null || nodeIds.isEmpty()) {
            return List.of();
        }
        List<DataValue> values = client
                .readValues(DEFAULT_MAX_AGE, TimestampsToReturn.Both, new ArrayList<>(nodeIds))
                .get(setting.getTimeout(), TimeUnit.MILLISECONDS);
        return values == null ? List.of() : values;
    }

    /**
     * 关闭会话。
     */
    @Override
    public synchronized void close() {
        org.eclipse.milo.opcua.sdk.client.OpcUaClient current = this.client;
        this.client = null;
        if (current == null) {
            return;
        }
        try {
            current.disconnect().get(Math.max(1_000L, setting.getTimeout()), TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // 关闭失败无补救动作；最多泄漏一次服务端会话，由服务端超时回收
        }
    }

    /**
     * 获取当前配置。
     *
     * @return 配置
     */
    public OpcUaSetting getSetting() {
        return setting;
    }

    private void requireConnected() {
        if (client == null) {
            throw new IllegalStateException("OPC UA 连接未建立");
        }
    }
}
