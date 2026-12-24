package com.chua.common.support.network.annotations;

import com.chua.common.support.network.server.parser.listener.CustomListenerParser;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ListenerParser} 门户测试：custom 实现的注解 → 事件方法映射。
 *
 * <p>门户入口 = {@code ServiceProvider.of(ListenerParser.class).getExtension(name)}；
 * 本批只测 classpath 内可用的 {@code custom} 实现（{@code javax} 实现需
 * {@code jakarta} 注解、本类只验其已注册与类别隔离）。
 * 断言落在「注册表、support 判定、四事件映射方法名、无注解类不支持」上。</p>
 */
class ListenerParserTest {

    static class Endpoint {
        @OnEventOpen
        public void onOpen() {
        }
        @OnEventMessage
        public void onMsg(String text) {
        }
        @OnEventClose
        public void onClose() {
        }
        @OnEventError
        public void onError(Throwable error) {
        }
        public void plain() {
        }
    }

    static class NoAnnotations {
        public void nothing() {
        }
    }

    @Test
    void customParserMapsFourEventsToMethods() {
        ListenerParser parser = ServiceProvider.of(ListenerParser.class).getExtension("custom");
        assertNotNull(parser);
        assertEquals(CustomListenerParser.class, parser.getClass());
        assertEquals(100, parser.getOrder(), "custom 优先级必须为 100（javax 为 0，custom 后执行覆盖）");
        assertTrue(parser.support(Endpoint.class), "含 @OnEvent* 的类必须支持");
        assertFalse(parser.support(NoAnnotations.class), "无监听注解的类必须不支持");

        Map<String, Method> parsed = parser.parse(Endpoint.class);
        assertEquals(Map.of("open", "onOpen", "message", "onMsg", "close", "onClose", "error", "onError"),
                parsed.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey, e -> e.getValue().getName())),
                "四事件必须全映射到对应方法，实际 " + parsed.keySet());
        assertTrue(parsed.values().stream().noneMatch(m -> m.getName().equals("plain")),
                "无注解方法不得入册");
    }

    @Test
    void javaxParserDoesNotSupportCustomAnnotations() {
        ListenerParser javax = ServiceProvider.of(ListenerParser.class).getExtension("javax");
        assertNotNull(javax);
        assertFalse(javax.support(Endpoint.class),
                "javax 解析器只认 jakarta 注解，不得误认自定义 @OnEvent*");
        assertEquals(0, javax.getOrder());
    }

    @Test
    void parseOfUnannotatedClassIsEmpty() {
        ListenerParser parser = ServiceProvider.of(ListenerParser.class).getExtension("custom");
        assertTrue(parser.parse(NoAnnotations.class).isEmpty(),
                "无注解类解析必须返回空映射而不是抛错");
    }
}
