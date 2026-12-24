package com.chua.spring.support.objects.environment;

import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.objects.environment.ConfigSourceProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.spring.support.configuration.SpringBeanUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigSourceProvider} 门户测试：Spring 环境桥接真实取用。
 *
 * <p>门户入口 = SPI 按名取 {@code spring} 实现后 {@code getPropertySources()}。
 * 真实链路：起真实 {@link AnnotationConfigApplicationContext}，向其环境
 * 首位放入 {@code MapPropertySource("probe-source")}，经框架既有注入点
 * {@link SpringBeanUtils#setApplicationContext} 注册上下文（与宿主启动同路），
 * 再经 SPI 取实现断言：注册表、桥接列表首位即 probe-source 且属性可读回、
 * 优先级自上而下递减、系统属性/环境源一并桥接；无上下文时回空列表不抛。</p>
 */
class ConfigSourceProviderTest {

    @AfterEach
    void clearContext() {
        SpringBeanUtils.setApplicationContext(null);
        SpringBeanUtils.clearApplicationContext();
    }

    @Test
    void emptyWhenNoContextIsWired() {
        SpringBeanUtils.setApplicationContext(null);
        ConfigSourceProvider provider = ServiceProvider.of(ConfigSourceProvider.class).getExtension("spring");
        assertNotNull(provider, "SPI 必须能取到 spring 配置源实现");
        List<PropertySource> sources = provider.getPropertySources();
        assertTrue(sources.isEmpty(),
                "未接线 ApplicationContext 时 spring 配置源必须返回空列表，实际 " + sources);
    }

    @Test
    void bridgesRealSpringPropertySources() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            Map<String, Object> map = new HashMap<>();
            map.put("app.name", "probe-app");
            map.put("app.port", 8787);
            ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("probe-source", map));
            ctx.refresh();
            SpringBeanUtils.setApplicationContext(ctx);

            ConfigSourceProvider provider = ServiceProvider.of(ConfigSourceProvider.class).getExtension("spring");
            assertNotNull(provider);
            List<PropertySource> sources = provider.getPropertySources();
            assertEquals(3, sources.size(), "probe + systemProperties + systemEnvironment 三源必须全桥接");

            PropertySource first = sources.get(0);
            assertEquals("probe-source", first.getName(), "首位必须是我们放入的环境源");
            assertEquals("probe-app", first.getProperty("app.name"), "桥接属性必须可读回");
            assertEquals(8787, first.getProperty("app.port"));

            assertEquals("systemProperties", sources.get(1).getName());
            assertEquals("systemEnvironment", sources.get(2).getName());
            assertTrue(first.getPriority() > sources.get(1).getPriority()
                            && sources.get(1).getPriority() > sources.get(2).getPriority(),
                    "优先级必须自上而下递减");
        }
    }
}
