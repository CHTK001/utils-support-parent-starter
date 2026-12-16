package com.chua.nacos.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.nacos.support.client.NacosClient;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NacosKvEngine} 的门户测试。
 *
 * <p><b>为什么这里没有真实读写断言</b>：Nacos 服务端没有可离线嵌入的等价物
 * （本地仓没有 nacos-server，也没有 curator-test 那样的测试服务端），起一个真 Nacos 需要外部部署。
 * 本类只断言**离线可验**的三件事：① SPI 名 {@code nacos} 能取到实例；
 * ② 读路径在服务端不可达时按 Nacos 客户端语义返回 {@code null}（与「key 不存在」不可区分，
 * 所以不能用 {@code get()==null} 判服务健康）；③ 写路径不可达时抛可读异常，不假装写成功。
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
    void unreachableServerYieldsNullOnRead() {
        try (NacosKvEngine engine = new NacosKvEngine(unreachable())) {
            // Nacos 客户端对「配置不存在」与「服务端不可达（无本地快照）」都返回 null：
            // 这是实现事实，不是本层的取舍；断言它，是为了防止有人把 get()==null 当成健康判据。
            assertNull(engine.get("any:key"), "不可达/不存在都返回 null（Nacos 客户端语义）");
            // 自增需要写回，不可达时同样在写路径失败
            IllegalStateException incrError = assertThrows(IllegalStateException.class,
                    () -> engine.incr("counter"),
                    "自增读不到值会按 0→1 写回，写失败必须抛异常");
            assertTrue(String.valueOf(incrError.getMessage()).contains("写入失败"),
                    "异常文案应指明写入失败: " + incrError.getMessage());
        }
    }

    @Test
    void unreachableServerFailsWrites() {
        try (NacosKvEngine engine = new NacosKvEngine(unreachable())) {
            IllegalStateException writeError = assertThrows(IllegalStateException.class,
                    () -> engine.put("any:key", "v"),
                    "写不可达必须抛异常，不能假装写成功");
            assertTrue(String.valueOf(writeError.getMessage()).contains("Nacos KV 写入失败"),
                    "异常文案应指明 Nacos KV 写入失败: " + writeError.getMessage());
        }
    }

    @Test
    void propertiesConstructorOwnsClient() {
        try (NacosKvEngine engine = new NacosKvEngine(unreachable())) {
            assertTrue(engine.ownsClient(), "Properties 构造应持有客户端并在 close 时释放");
        }
    }
}
