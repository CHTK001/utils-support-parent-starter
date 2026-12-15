package com.chua.mqtt.support.idempotent;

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
 * {@link MqttIdempotentProvider} 门户测试：SPI 注册常跑；
 * 抢占语义需真实 broker（系统属性 {@code kit.mqtt.broker} 门控），无属性记未实测。
 */
class MqttIdempotentProviderTest {

    @Test
    void spiResolvesMqtt() {
        assertNotNull(ServiceProvider.of(IdempotentProvider.class).getExtension("mqtt"),
                "mqtt 幂等提供者必须已注册（本模块索引）");
    }

    @Test
    @EnabledIfSystemProperty(named = "kit.mqtt.broker", matches = ".+")
    void retainedClaimSemantics() {
        com.chua.mqtt.support.client.MqttClientWrapper client =
                com.chua.mqtt.support.client.MqttClientWrapper.builder()
                        .broker(System.getProperty("kit.mqtt.broker"))
                        .clientId("mqtt-idem-test-" + System.nanoTime())
                        .build().start();
        String scene = "mqtt-idem-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(scene)
                .ttl(Duration.ofMinutes(1))
                .provider(new MqttIdempotentProvider(client));

        String key = "k1";
        assertEquals("OK", flow.execute(key, () -> "OK"));
        assertNull(flow.execute(key, () -> "AGAIN"), "同一键第二次必须被 retained 状态拦截");
        assertTrue(flow.isProcessed(key));
        flow.execute("cleanup", () -> "x");
        client.close();
    }
}
