package com.chua.filesystem.support.config.parser;

import com.chua.common.support.config.parser.ConfigParser;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigParser} 门户测试：yaml 与 toml 两实现的真实解析。
 *
 * <p>门户入口 = SPI 按名取实现后 {@code parse(urlPath, InputStream)} 返回 {@link PropertySource}。
 * 断言落在业务结论上：注册表、嵌套结构展开为点分键、标量类型保持、字符串值正确、
 * 未知实现回 null（ConfigParser 无默认回落）。</p>
 */
class ConfigParserTest {

    private static PropertySource parse(String name, String text) {
        ConfigParser parser = ServiceProvider.of(ConfigParser.class).getExtension(name);
        assertNotNull(parser, name + " 解析器必须可 SPI 取到");
        PropertySource source = parser.parse("mem-" + name,
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(source, "parse 必须返回非空 PropertySource");
        return source;
    }

    @Test
    void yamlAndTomlAreRegistered() {
        Set<String> names = ServiceProvider.of(ConfigParser.class).getExtensions();
        assertTrue(names.contains("YAML"), "注册表必须含 YAML，实际 " + names);
        assertTrue(names.contains("TOML"), "注册表必须含 TOML，实际 " + names);
        assertNull(ServiceProvider.of(ConfigParser.class).getExtension("no-such-parser"),
                "未知实现必须返回 null");
    }

    @Test
    void yamlFlattensNestedKeys() {
        PropertySource source = parse("yaml", "server:\n  port: 8080\n  host: localhost\nname: demo\n");
        Map<String, Object> map = source.toMap();
        assertEquals("demo", map.get("name"));
        Object server = map.get("server");
        assertTrue(server instanceof Map, "server 必须展开为嵌套 Map，实际 " + server);
        assertEquals(8080, ((Map<?, ?>) server).get("port"));
        assertEquals("localhost", ((Map<?, ?>) server).get("host"));
        assertEquals("demo", source.getString("name"));
    }

    @Test
    void tomlFlattensSectionKeys() {
        PropertySource source = parse("toml", "title = \"demo\"\n[server]\nport = 8080\n");
        Map<String, Object> map = source.toMap();
        assertEquals("demo", map.get("title"));
        assertEquals(8080, map.get("server.port"),
                "TOML 区段必须展开为点分键，实际 " + map);
    }
}
