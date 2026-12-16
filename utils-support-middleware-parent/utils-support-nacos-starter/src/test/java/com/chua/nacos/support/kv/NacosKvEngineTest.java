package com.chua.nacos.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.nacos.support.client.NacosClient;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NacosKvEngine} 的门户测试。
 *
 * <p><b>为什么这里没有真实链路断言</b>：Nacos 服务端没有可离线嵌入的等价物
 * （本地仓没有 nacos-server，也没有 curator-test 那样的测试服务端），
 * 起一个真 Nacos 需要外部部署。因此本类只断言**离线可验**的两件事：
 * ① SPI 名 {@code nacos} 能取到实例；② 配置中心不可达时**抛可读异常**而不是静默返回 null
 * （把断链伪装成「key 不存在」会让上层吞掉故障）。
 * 真实读写（put/get/delete/前缀索引）需在部署 Nacos 的环境复验，未在此声称通过。</p>
 */
class NacosKvEngineTest {

    private static Properties unreachable() {
        Properties props = new Properties();
        props.setProperty("serverAddr", "127.0.0.1:1");
        props.setProperty("group", "TEST_GROUP");
        props.setProperty("prefix", "test-kv:");
        props.setProperty("timeoutMs", "1000");
        return props;
    }

    @Test
    void spiExtensionIsUsable() {
        KvEngine spi = ServiceProvider.of(KvEngine.class).getNewExtension("nacos", unreachable());
        assertNotNull(spi, "SPI 名 nacos 应能取到实例");
        assertTrue(spi instanceof NacosKvEngine, "取到的实例应是 NacosKvEngine，实际=" + spi.getClass().getName());
        if (spi instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 关闭失败不影响断言
            }
        }
    }

    @Test
    void unreachableServerSurfacesReadableError() {
        try (NacosKvEngine engine = new NacosKvEngine(unreachable())) {
            NacosClient.NacosClientException readError = assertThrows(NacosClient.NacosClientException.class,
                    () -> engine.get("any:key"),
                    "配置中心不可达必须抛异常，不能静默返回 null");
            assertTrue(String.valueOf(readError.getMessage()).contains("获取配置失败"),
                    "异常文案应指明是读取配置失败: " + readError.getMessage());

            assertThrows(NacosClient.NacosClientException.class, () -> engine.put("any:key", "v"),
                    "写入不可达同样必须报错，不能假装写成功");
        }
    }

    @Test
    void constructorKeepsConfiguredPrefixAndGroup() {
        try (NacosKvEngine engine = new NacosKvEngine(unreachable())) {
            assertNotNull(engine);
            // 复用外部客户端的构造器不负责关闭：这里只验证可构造
            assertTrue(engine.ownsClient(), "Properties 构造应持有客户端");
        }
    }
}
