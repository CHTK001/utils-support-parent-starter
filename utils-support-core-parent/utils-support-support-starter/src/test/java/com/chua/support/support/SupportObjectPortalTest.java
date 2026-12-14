package com.chua.support.support;

import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.impl.JdkTcpServer;
import com.chua.common.support.network.tcp.JdkTcpClient;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.support.support.client.SupportObjectClient;
import com.chua.support.support.protocol.SupportAuth;
import com.chua.support.support.protocol.SupportFrame;
import com.chua.support.support.protocol.SupportManifest;
import com.chua.support.support.server.InMemorySupportPayloadStore;
import com.chua.support.support.server.SupportTcpServerFactory;
import com.chua.support.support.spi.AppKeySupportAuthenticator;
import com.chua.support.support.spi.SupportUpdateListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 门户测试：SupportObjectClient 是唯一被测门户，内部的帧编解码、keylog 传输、
 * Marker 创建全部经真实回环链路观测到，不为实现类另建测试。
 *
 * <p>前置：动态标记器 "dynamic" 来自 asm-starter。本测试类在 classpath 无该
 * 实现时整组跳过（{@link org.junit.jupiter.api.Assumptions}），不伪造通过。</p>
 */
class SupportObjectPortalTest {

    private static final String OBJECT_ID = "portal.greeter";
    private static final String APP_KEY = "portal-app";
    private static final String SECRET = "portal-secret-2026";
    private static final String MANIFEST_SECRET = "manifest-sign-secret";

    private InMemorySupportPayloadStore store;
    private JdkTcpServer server;
    private JdkTcpClient clientTransport;
    private SupportObjectClient client;
    private SupportKeyPairs.KeyPair keyPair;
    private String sourceV1;
    private String sourceV2;
    private final java.util.List<String> events = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        ScriptMarker probe = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        org.junit.jupiter.api.Assumptions.assumeTrue(probe != null,
                "classpath 无 dynamic 标记器(asm-starter)，本门户测试跳过");

        keyPair = SupportKeyPairs.generate();
        store = new InMemorySupportPayloadStore();
        store.publish(OBJECT_ID, sourceV1(), 64);

        ServerSetting setting = ServerSetting.defaults();
        setting.setPort(0);
        setting.setHost("127.0.0.1");
        setting.setEncrypt(true);
        setting.setEncryptType("keylog");
        setting.setEncryptKey(keyPair.serverKey());
        server = SupportTcpServerFactory.createAndStart(setting, store,
                new AppKeySupportAuthenticator(Map.of(APP_KEY, SECRET)), MANIFEST_SECRET);

        clientTransport = new JdkTcpClient().encrypt("keylog", keyPair.clientKey());
        client = new SupportObjectClient(clientTransport, "127.0.0.1", server.getPort(),
                APP_KEY, SECRET, MANIFEST_SECRET);
        client.register(new SupportObjectClient.Registration(OBJECT_ID, "dynamic", new Object[0]));
        client.addListener(new SupportUpdateListener() {
            @Override
            public void onUpdated(String objectId, long version, Object instance) {
                events.add("UPDATED:" + objectId + ":" + version);
            }

            @Override
            public void onFailed(String objectId, long version, Throwable throwable) {
                events.add("FAILED:" + objectId + ":" + version + ":" + throwable.getMessage());
            }

            @Override
            public void onNotChanged(String objectId, long version) {
                events.add("SAME:" + objectId + ":" + version);
            }
        });
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.close();
        }
        if (clientTransport != null) {
            try {
                clientTransport.close();
            } catch (Exception ignored) {
                // 测试收尾：传输已随客户端关停，无需放大
            }
        }
        if (server != null) {
            server.stop();
        }
    }

    private String sourceV1() {
        return """
                public class PortalGreeter {
                    public String greet() { return "hello-v1"; }
                }
                """;
    }

    private String sourceV2() {
        return """
                public class PortalGreeter {
                    public String greet() { return "hello-v2"; }
                }
                """;
    }

    /** 经门户以字符串调实例方法（不依赖具体类，动态类跨类加载器走反射）。 */
    private String callGreet(Object instance) throws Exception {
        Method method = instance.getClass().getMethod("greet");
        return String.valueOf(method.invoke(instance));
    }

    @Test
    void firstPullBuildsObjectThroughMarker() throws Exception {
        client.pollOnce();

        Object instance = client.get(OBJECT_ID);
        assertNotNull(instance, "首次拉取应建出对象");
        assertEquals("hello-v1", callGreet(instance));
        assertEquals(1, client.currentVersion(OBJECT_ID));
        assertTrue(events.contains("UPDATED:" + OBJECT_ID + ":1"), "应触发更新监听: " + events);
    }

    @Test
    void secondPullWithoutNewVersionKeepsInstance() throws Exception {
        client.pollOnce();
        Object first = client.get(OBJECT_ID);
        assertNotNull(first);

        client.pollOnce();

        assertSame(first, client.get(OBJECT_ID), "版本未变不应重编译换实例");
        assertEquals(1, client.currentVersion(OBJECT_ID));
        assertTrue(events.contains("SAME:" + OBJECT_ID + ":1"), "应走 NOT_CHANGED 短路: " + events);
    }

    @Test
    void newVersionReplacesInstanceAndNotifies() throws Exception {
        client.pollOnce();
        Object first = client.get(OBJECT_ID);
        assertEquals("hello-v1", callGreet(first));

        store.publish(OBJECT_ID, sourceV2(), 64);
        client.pollOnce();

        Object second = client.get(OBJECT_ID);
        assertNotNull(second);
        assertEquals("hello-v2", callGreet(second));
        assertEquals(2, client.currentVersion(OBJECT_ID));
        assertTrue(second != first, "新版本应是新实例");
        assertTrue(events.contains("UPDATED:" + OBJECT_ID + ":2"), "应触发 v2 更新监听: " + events);
    }

    @Test
    void unauthenticatedPullKeepsNoInstance() {
        // 另起一个用错密钥的客户端打同一服务端：认证拒绝，不应建对象也不应抛线程外异常
        SupportObjectClient rogue = new SupportObjectClient(clientTransport, "127.0.0.1", server.getPort(),
                APP_KEY, "wrong-secret", MANIFEST_SECRET);
        rogue.register(new SupportObjectClient.Registration(OBJECT_ID, "dynamic", new Object[0]));
        AtomicInteger failed = new AtomicInteger();
        rogue.addListener(new SupportUpdateListener() {
            @Override
            public void onFailed(String objectId, long version, Throwable throwable) {
                failed.incrementAndGet();
            }
        });
        try {
            rogue.pollOnce();
            assertNull(rogue.get(OBJECT_ID), "未认证不应建对象");
            assertEquals(0, rogue.currentVersion(OBJECT_ID));
            assertTrue(failed.get() >= 1, "应回调失败监听");
        } finally {
            rogue.close();
        }
    }

    @Test
    void tamperedManifestSignatureIsRejected() {
        // 服务端用另一把签发密钥：客户端验签必然失败，旧状态保持零
        InMemorySupportPayloadStore other = new InMemorySupportPayloadStore();
        other.publish(OBJECT_ID, sourceV1(), 64);
        ServerSetting badSetting = ServerSetting.defaults();
        badSetting.setPort(0);
        badSetting.setHost("127.0.0.1");
        badSetting.setEncrypt(true);
        badSetting.setEncryptType("keylog");
        badSetting.setEncryptKey(keyPair.serverKey());
        JdkTcpServer badServer = SupportTcpServerFactory.createAndStart(badSetting, other,
                new AppKeySupportAuthenticator(Map.of(APP_KEY, SECRET)), "different-sign-secret");
        try {
            SupportObjectClient strict = new SupportObjectClient(clientTransport, "127.0.0.1", badServer.getPort(),
                    APP_KEY, SECRET, MANIFEST_SECRET);
            strict.register(new SupportObjectClient.Registration(OBJECT_ID, "dynamic", new Object[0]));
            try {
                strict.pollOnce();
                assertNull(strict.get(OBJECT_ID), "清单验签失败不应建对象");
                assertEquals(0, strict.currentVersion(OBJECT_ID));
            } finally {
                strict.close();
            }
        } finally {
            badServer.stop();
        }
    }

    @Test
    void batchedPollKeepsWorkingAfterStart() throws Exception {
        client.start(120, 0);
        long deadline = System.currentTimeMillis() + 8000;
        while (client.get(OBJECT_ID) == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(60);
        }
        assertNotNull(client.get(OBJECT_ID), "定时拉取应在窗口内建对象");
        assertEquals("hello-v1", callGreet(client.get(OBJECT_ID)));
    }

    @Test
    void manifestAndAuthContractsHold() {
        // 契约级断言：manifest 摘要/签名内容、auth 签名互通（真实算法，非假数据）
        byte[] src = sourceV1().getBytes(StandardCharsets.UTF_8);
        SupportManifest manifest = SupportManifest.of(OBJECT_ID, 7, src, 32, 12345L);
        assertTrue(manifest.matchesSource(src));
        assertEquals(12345L, manifest.issuedAt());
        assertTrue(manifest.fragmentCount() >= 1);

        String digest = SupportManifest.sha256Hex(src);
        SupportAuth auth = SupportAuth.signed(APP_KEY, SECRET, 123456L, "00112233aabbccdd", digest);
        assertTrue(auth.verify(SECRET, digest, 123456L, 60_000));
        assertTrue(!auth.verify("other", digest, 123456L, 60_000), "错密钥必须验不过");
        assertTrue(!auth.verify(SECRET, digest, 123456L + 120_000, 60_000), "超窗必须拒");
        // 同一认证材料经 AppKeySupportAuthenticator 只认一次（nonce 去重）
        AppKeySupportAuthenticator once = new AppKeySupportAuthenticator(Map.of(APP_KEY, SECRET), 60_000);
        SupportAuth fresh = SupportAuth.signed(APP_KEY, SECRET, System.currentTimeMillis(), "ffeeddccbbaa9988", digest);
        Map<String, String> holder = new ConcurrentHashMap<>();
        holder.put("k", "v");
        assertTrue(once.authenticate(fresh, digest));
        assertTrue(!once.authenticate(fresh, digest), "同 nonce 第二次必须拒（防重放）");
    }

    @Test
    void inconsistentManifestAndEmptySourceAreRejected() {
        byte[] src = sourceV1().getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> new SupportManifest(
                OBJECT_ID, 8, src.length, 999, 32, SupportManifest.sha256Hex(src), 1L, ""));
        assertThrows(IllegalArgumentException.class, () -> store.publish(OBJECT_ID, "  ", 64));
    }

    @Test
    void versionHistoryRollbackAndStatusAreVisibleThroughPortal() throws Exception {
        client.pollOnce();
        assertEquals("hello-v1", callGreet(client.get(OBJECT_ID)));
        var ok = client.status(OBJECT_ID);
        assertNotNull(ok);
        assertEquals(1, ok.currentVersion());
        assertEquals(0, ok.consecutiveFailures());
        assertTrue(ok.instancePresent());

        store.publish(OBJECT_ID, sourceV2(), 64);
        assertEquals(2, store.versions(OBJECT_ID).size());
        var rolled = store.rollback(OBJECT_ID, 1, 64);
        assertEquals(3, rolled.version());
        assertEquals(store.manifest(OBJECT_ID, 1).sourceSha256(), rolled.sourceSha256());
        assertEquals(sourceV1(), store.source(OBJECT_ID, 3));
        client.pollOnce();
        assertEquals("hello-v1", callGreet(client.get(OBJECT_ID)));
        assertEquals(3, client.currentVersion(OBJECT_ID));

        client.register(new SupportObjectClient.Registration(OBJECT_ID, "unknown-marker", new Object[0]));
        assertEquals(0, client.currentVersion(OBJECT_ID), "登记变更应重置旧 Holder");
        assertNull(client.get(OBJECT_ID));
    }

    @Test
    void fileStoreSurvivesRestartAndKeepsHistory() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("support-store-");
        try {
            var fileStore = new com.chua.support.support.server.FileSupportPayloadStore(dir);
            fileStore.publish(OBJECT_ID, sourceV1(), 64);
            fileStore.publish(OBJECT_ID, sourceV2(), 64);
            var reopened = new com.chua.support.support.server.FileSupportPayloadStore(dir);
            assertEquals(2, reopened.versions(OBJECT_ID).size());
            assertEquals(sourceV2(), reopened.source(OBJECT_ID, 2));
            var rolled = reopened.rollback(OBJECT_ID, 1, 64);
            assertEquals(3, rolled.version());
            assertEquals(sourceV1(), reopened.source(OBJECT_ID, 3));
            assertTrue(reopened.remove(OBJECT_ID));
            assertEquals(0, reopened.versions(OBJECT_ID).size());
        } finally {
            try (var walk = java.nio.file.Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { java.nio.file.Files.deleteIfExists(p); } catch (Exception ignored) { }
                });
            }
        }
    }

    @Test
    void trailingFrameBytesAreRejected() {
        SupportFrame.PullRequest request = new SupportFrame.PullRequest(
                SupportFrame.OP_MANIFEST, OBJECT_ID, 0, -1, null);
        byte[] frame = java.util.Arrays.copyOf(request.encode(), request.encode().length + 1);
        assertThrows(IllegalArgumentException.class, () -> SupportFrame.PullRequest.decode(frame));
    }
}
