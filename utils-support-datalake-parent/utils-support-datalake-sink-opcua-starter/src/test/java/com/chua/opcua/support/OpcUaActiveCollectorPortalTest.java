package com.chua.opcua.support;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.DataHandler;
import org.eclipse.milo.opcua.sdk.core.AccessLevel;
import org.eclipse.milo.opcua.sdk.server.OpcUaServer;
import org.eclipse.milo.opcua.sdk.server.api.ManagedNamespace;
import org.eclipse.milo.opcua.sdk.server.api.config.OpcUaServerConfig;
import org.eclipse.milo.opcua.sdk.server.identity.AnonymousIdentityValidator;
import org.eclipse.milo.opcua.sdk.server.nodes.UaVariableNode;
import org.eclipse.milo.opcua.stack.core.Identifiers;
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.DateTime;
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText;
import org.eclipse.milo.opcua.stack.core.types.builtin.QualifiedName;
import org.eclipse.milo.opcua.stack.core.types.builtin.Variant;
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode;
import org.eclipse.milo.opcua.stack.core.types.structured.BuildInfo;
import org.eclipse.milo.opcua.stack.server.EndpointConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OPC UA 主动采集器的门户测试：进程内起一个真实 OPC UA 服务端（Milo SDK Server，
 * 监听 127.0.0.1 随机端口、SecurityPolicy=None），由采集器走真实二进制协议读节点。
 *
 * <p>覆盖：正常值读取与投递、未知节点返回 Bad 状态码不抛异常、无点位配置 fail-fast。
 * 不 mock 协议；服务端是真实实现，只是没有物理设备。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OpcUaActiveCollectorPortalTest {

    private static OpcUaServer server;

    private static TestNamespace namespace;

    private static int port;

    @BeforeAll
    static void startServer() throws Exception {
        port = freePort();
        EndpointConfiguration endpoint = EndpointConfiguration.newBuilder()
                .setBindAddress("127.0.0.1")
                .setBindPort(port)
                .setHostname("127.0.0.1")
                .setPath("/chua-test")
                .setSecurityPolicy(SecurityPolicy.None)
                .setSecurityMode(MessageSecurityMode.None)
                .addTokenPolicy(OpcUaServerConfig.USER_TOKEN_POLICY_ANONYMOUS)
                .build();
        OpcUaServerConfig config = OpcUaServerConfig.builder()
                .setApplicationName(LocalizedText.english("chua-opcua-test"))
                .setApplicationUri("urn:chua:opcua:test")
                .setProductUri("urn:chua:opcua:test")
                .setBuildInfo(new BuildInfo("urn:chua:opcua:test", "CH", "chua-opcua-test",
                        "4.0.0.51", "", DateTime.now()))
                .setEndpoints(Set.of(endpoint))
                .setIdentityValidator(AnonymousIdentityValidator.INSTANCE)
                .build();
        server = new OpcUaServer(config);
        server.startup().get(30, TimeUnit.SECONDS);
        namespace = new TestNamespace(server);
        server.getAddressSpaceManager().register(namespace);
        namespace.addDouble("Test.Temp", 42.5d);
        namespace.addString("Test.Line", "line-1");
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (server != null) {
            server.shutdown().get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    void collectsValuesFromRealServer() {
        List<DataEnvelope> received = new ArrayList<>();
        OpcUaActiveCollector collector = collector(received, 300L, List.of(
                point("温度", "ns=" + namespace.getNamespaceIndex() + ";s=Test.Temp"),
                point("线体", "ns=" + namespace.getNamespaceIndex() + ";s=Test.Line"),
                point("缺失", "ns=" + namespace.getNamespaceIndex() + ";s=Test.Missing")));
        try {
            collector.start(0);
            awaitEvents(received, 3, 20_000L);
            Map<String, Map<String, Object>> byName = indexByName(received);
            assertEquals(42.5d, byName.get("温度").get("value"));
            assertEquals("GOOD", byName.get("温度").get("status"));
            assertEquals("line-1", byName.get("线体").get("value"));
            assertEquals("GOOD", byName.get("线体").get("status"));
            assertEquals("BAD", byName.get("缺失").get("status"));
            assertTrue(((Number) byName.get("缺失").get("statusCode")).longValue() != 0L,
                    "未知节点必须带非零 Bad 状态码");
            assertTrue(((Number) collector.getStatus().get("delivered")).longValue() >= 3L);
        } finally {
            collector.stop();
        }
    }

    @Test
    void rejectsConfigWithoutPoints() {
        OpcUaActiveCollector collector = collector(new ArrayList<>(), 300L, List.of());
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> collector.start(0));
        assertTrue(error.getMessage().contains("points"));
        assertTrue(!collector.isRunning());
    }

    @Test
    void rejectsNodeIdWithoutNamespace() {
        OpcUaActiveCollector collector = collector(new ArrayList<>(), 300L, List.of(point("坏点", "not-a-node-id")));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> collector.start(0));
        assertTrue(error.getMessage().contains("nodeId"));
    }

    private static OpcUaActiveCollector collector(List<DataEnvelope> received, long interval,
                                                  List<Map<String, Object>> points) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("endpoint", "opc.tcp://127.0.0.1:" + port + "/chua-test");
        config.put("interval", interval);
        config.put("timeout", 10_000);
        config.put("source", "opcua-line1");
        config.put("points", points);
        OpcUaActiveCollector collector = new OpcUaActiveCollector();
        collector.configure(config);
        collector.registerMapping("opcua-line1", "pipe-opcua");
        collector.setHandler((pipelineId, envelope) -> received.add(envelope));
        return collector;
    }

    private static Map<String, Object> point(String name, String nodeId) {
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("name", name);
        point.put("nodeId", nodeId);
        return point;
    }

    private static Map<String, Map<String, Object>> indexByName(List<DataEnvelope> received) {
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (DataEnvelope envelope : received) {
            Object name = envelope.getParsed().get("point");
            if (name != null) {
                byName.putIfAbsent(String.valueOf(name), envelope.getParsed());
            }
        }
        return byName;
    }

    private static void awaitEvents(List<DataEnvelope> received, int expected, long budgetMillis) {
        long deadline = System.currentTimeMillis() + budgetMillis;
        while (System.currentTimeMillis() < deadline) {
            synchronized (received) {
                if (received.size() >= expected) {
                    return;
                }
            }
            sleep(100L);
        }
        assertTrue(received.size() >= expected,
                "等待 " + expected + " 条事件超时，实际 " + received.size());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /**
     * 测试命名空间：暴露 Double / String 变量节点。
     */
    private static final class TestNamespace extends ManagedNamespace {

        private TestNamespace(OpcUaServer server) {
            super(server, "urn:chua:opcua:test");
        }

        private void addDouble(String id, double value) {
            Variant variant = new Variant(value);
            DataValue dataValue = new DataValue(variant);
            add(id, dataValue, Identifiers.Double);
        }

        private void addString(String id, String value) {
            Variant variant = new Variant(value);
            DataValue dataValue = new DataValue(variant);
            add(id, dataValue, Identifiers.String);
        }

        private void add(String id, DataValue value, org.eclipse.milo.opcua.stack.core.types.builtin.NodeId dataType) {
            UaVariableNode node = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
                    .setNodeId(newNodeId(id))
                    .setBrowseName(newQualifiedName(id))
                    .setDisplayName(LocalizedText.english(id))
                    .setDataType(dataType)
                    .setTypeDefinition(Identifiers.BaseDataVariableType)
                    .setAccessLevel(AccessLevel.READ_WRITE)
                    .setUserAccessLevel(AccessLevel.READ_WRITE)
                    .setValue(value)
                    .build();
            getNodeManager().addNode(node);
            org.eclipse.milo.opcua.stack.core.types.builtin.NodeId nodeId = node.getNodeId();
            org.eclipse.milo.opcua.stack.core.types.builtin.ExpandedNodeId target = nodeId.expanded();
            org.eclipse.milo.opcua.sdk.core.Reference reference = new org.eclipse.milo.opcua.sdk.core.Reference(
                    org.eclipse.milo.opcua.stack.core.Identifiers.ObjectsFolder,
                    org.eclipse.milo.opcua.stack.core.Identifiers.Organizes,
                    target,
                    org.eclipse.milo.opcua.sdk.core.Reference.Direction.FORWARD);
            getNodeManager().addReference(reference);
        }

        @Override
        public void onDataItemsCreated(java.util.List<org.eclipse.milo.opcua.sdk.server.api.DataItem> items) {
            // 测试不建立订阅，无需处理监控项
        }

        @Override
        public void onDataItemsModified(java.util.List<org.eclipse.milo.opcua.sdk.server.api.DataItem> items) {
            // 测试不建立订阅，无需处理监控项
        }

        @Override
        public void onDataItemsDeleted(java.util.List<org.eclipse.milo.opcua.sdk.server.api.DataItem> items) {
            // 测试不建立订阅，无需处理监控项
        }

        @Override
        public void onMonitoringModeChanged(java.util.List<org.eclipse.milo.opcua.sdk.server.api.MonitoredItem> items) {
            // 测试不建立订阅，无需处理监控项
        }
    }
}
