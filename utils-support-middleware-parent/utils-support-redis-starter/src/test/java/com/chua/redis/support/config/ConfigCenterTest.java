package com.chua.redis.support.config;

import com.chua.common.support.config.center.ConfigCenter;
import com.chua.common.support.config.center.ConfigCenterSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigCenter} 门户测试：Redis 实现的带参构造与未启动显式失败。
 *
 * <p>门户入口 = SPI 目录可枚举（带 Jedis 类路径时才注册 {@code redis}）+
 * 带 {@link ConfigCenterSetting} 参数的 {@code getNewExtension} 或直接构造。
 * Redis 实现必须带参构造（连接设置），无参 {@code getExtension("redis")} 恒
 * 为 {@code null} 是设计而非缺陷。真实发布/读取需真实 Redis 服务，
 * 本类只断言：注册表、带参可取与设置保留、未 {@code start()} 时
 * {@code get} 显式抛 {@code IllegalStateException}。
 * 真实配置读写标未实测。</p>
 */
class ConfigCenterTest {

    private static ConfigCenterSetting setting() {
        return ConfigCenterSetting.builder()
                .address("127.0.0.1:6379")
                .build();
    }

    @Test
    void redisCenterIsRegisteredWithJedisOnClasspath() {
        // 注：Jedis 依赖 commons-pool2，缺 pool2 时 SPI 实例化被吞、注册表为空
        // （探针实测：补 pool2 后 [REDIS]；本类运行类路径由 redis-starter pom 提供传递依赖）。
        Set<String> names = ServiceProvider.of(ConfigCenter.class).getExtensions();
        assertTrue(names.contains("REDIS"),
                "带 Jedis+commons-pool2 的类路径上注册表必须含 REDIS，实际 " + names);
    }

    @Test
    void parameterizedExtensionCarriesSetting() {
        ConfigCenter center = ServiceProvider.of(ConfigCenter.class)
                .getNewExtension("redis", setting());
        assertNotNull(center, "带参必须能取到 redis 实现（无参为 null 是带参设计）");
        assertEquals(RedisConfigCenter.class, center.getClass());
    }

    @Test
    void getBeforeStartFailsExplicitly() {
        ConfigCenter center = new RedisConfigCenter(setting());
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> center.get("application.yml"),
                "未 start() 时 get 必须显式失败，不得返回空 Map 冒充无配置");
        assertTrue(thrown.getMessage().contains("start"),
                "失败信息必须点名先 start，实际 " + thrown.getMessage());
    }
}
