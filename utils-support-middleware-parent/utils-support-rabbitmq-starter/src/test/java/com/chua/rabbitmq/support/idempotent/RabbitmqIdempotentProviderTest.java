package com.chua.rabbitmq.support.idempotent;

import com.chua.common.support.task.idempotent.IdempotentFlow;
import com.chua.common.support.task.idempotent.IdempotentProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RabbitmqIdempotentProvider} 门户测试：SPI 注册常跑；
 * 抢占语义需真实 broker（系统属性 {@code kit.rabbitmq.host/port} 门控），无属性记未实测。
 */
class RabbitmqIdempotentProviderTest {

    @Test
    void spiResolvesRabbitmq() {
        assertNotNull(ServiceProvider.of(IdempotentProvider.class).getExtension("rabbitmq"),
                "rabbitmq 幂等提供者必须已注册（本模块索引）");
    }

    @Test
    @EnabledIfSystemProperty(named = "kit.rabbitmq.host", matches = ".+")
    void queueClaimSemantics() {
        com.chua.rabbitmq.support.client.RabbitmqClient client =
                com.chua.rabbitmq.support.client.RabbitmqClient.builder()
                        .host(System.getProperty("kit.rabbitmq.host"))
                        .port(Integer.parseInt(System.getProperty("kit.rabbitmq.port", "5672")))
                        .username(System.getProperty("kit.rabbitmq.username", "guest"))
                        .password(System.getProperty("kit.rabbitmq.password", "guest"))
                        .build().start();
        String scene = "rabbit-idem-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(scene)
                .ttl(Duration.ofMinutes(1))
                .provider(new RabbitmqIdempotentProvider(client));

        String key = "k1";
        assertEquals("OK", flow.execute(key, () -> "OK"));
        assertNull(flow.execute(key, () -> "AGAIN"), "同一键第二次必须被队列状态拦截");
        assertTrue(flow.isProcessed(key));
        flow.execute("cleanup", () -> "x");
        client.close();
    }
}
