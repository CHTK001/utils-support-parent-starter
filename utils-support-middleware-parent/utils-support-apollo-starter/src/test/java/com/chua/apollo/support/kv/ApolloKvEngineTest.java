package com.chua.apollo.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ApolloKvEngine} 的门户测试。
 *
 * <p><b>为什么没有真实读写断言</b>：Apollo 只读（apollo-client 无写 API），且本地没有可离线
 * 起一个 Apollo config service 的手段（不像 ZooKeeper 那样能内嵌服务端）。
 * 本类断言**离线可验**的三件事：① SPI 名 {@code apollo} 能取到实例；
 * ② 写路径三个方法都抛 {@code UnsupportedOperationException} 且文案指向 OpenAPI（不静默丢写）；
 * ③ 缺少 {@code appId} 时构造直接报错（配置错误早失败，不留到运行期）。</p>
 *
 * <p>读路径（{@code get/containsKey/findAllByPrefix}）需要真实 Apollo 配置服务，
 * 未在此声称通过；部署 Apollo 后应按本类扩充用例。</p>
 */
class ApolloKvEngineTest {

    private static Properties unreachable() {
        Properties props = new Properties();
        props.setProperty("appId", "kv-test-app");
        props.setProperty("meta", "http://127.0.0.1:1");
        props.setProperty("namespace", "application");
        return props;
    }

    @Test
    void spiExtensionIsUsable() {
        KvEngine spi = ServiceProvider.of(KvEngine.class).getNewExtension("apollo", unreachable());
        assertNotNull(spi, "SPI 名 apollo 应能取到实例");
        assertTrue(spi instanceof ApolloKvEngine, "取到的实例应是 ApolloKvEngine，实际=" + spi.getClass().getName());
        if (spi instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 关闭失败不影响断言
            }
        }
    }

    @Test
    void writesAreRejectedWithOpenApiHint() {
        try (ApolloKvEngine engine = new ApolloKvEngine(unreachable())) {
            UnsupportedOperationException putError = assertThrows(UnsupportedOperationException.class,
                    () -> engine.put("any:key", "v"), "只读实现不得假装写入成功");
            assertTrue(String.valueOf(putError.getMessage()).contains("OpenAPI"),
                    "文案应指出写入要走 OpenAPI: " + putError.getMessage());

            assertThrows(UnsupportedOperationException.class, () -> engine.delete("any:key"));
            assertThrows(UnsupportedOperationException.class, () -> engine.incr("counter"));
        }
    }

    @Test
    void missingAppIdFailsFast() {
        Properties props = new Properties();
        props.setProperty("meta", "http://127.0.0.1:1");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new ApolloKvEngine(props));
        assertTrue(String.valueOf(error.getMessage()).contains("appId"), error.getMessage());
    }
}
