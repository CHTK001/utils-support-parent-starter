package com.chua.filesystem.support.config.parser;

import com.chua.common.support.config.parser.ConfigParser;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigParser} 门户测试：yaml / toml / ini / dotenv / properties-xml / xml 六实现的真实解析。
 *
 * <p>门户入口 = SPI 按名取实现后 {@code parse(urlPath, InputStream)} 返回 {@link PropertySource}。
 * 断言落在业务结论上：注册表（含 {@code .yml} 别名）、嵌套结构与扁平结构都能按点号路径取值、
 * 节/元素/区段当分组整体取出、标量类型保持、引号/注释/续行的处理、YAML 多文档与安全构造、
 * XML 拒绝外部实体、未知实现回 null（ConfigParser 无默认回落）、解析不得关闭调用方传入的流。</p>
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
    void yamlAndTomlAndIniAreRegistered() {
        Set<String> names = ServiceProvider.of(ConfigParser.class).getExtensions();
        assertTrue(names.contains("YAML"), "注册表必须含 YAML，实际 " + names);
        assertTrue(names.contains("YML"), "注册表必须含 YML（.yml 扩展名），实际 " + names);
        assertTrue(names.contains("TOML"), "注册表必须含 TOML，实际 " + names);
        assertTrue(names.contains("INI"), "注册表必须含 INI，实际 " + names);
        assertTrue(names.contains("CFG"), "注册表必须含 CFG，实际 " + names);
        assertTrue(names.contains("DOTENV"), "注册表必须含 DOTENV，实际 " + names);
        assertTrue(names.contains("PROPERTIES-XML"), "注册表必须含 PROPERTIES-XML，实际 " + names);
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
        assertEquals(8080, source.getInteger("server.port"), "嵌套结构必须能按点号路径取值");
    }

    @Test
    void ymlAliasReachesTheYamlParser() {
        PropertySource source = parse("yml", "server:\n  port: 8080\n");
        assertEquals(8080, source.getInteger("server.port"),
                ".yml 扩展名必须能取到 yaml 解析器（ObjectContextConfigLoader 直接用扩展名做 SPI 名）");
    }

    @Test
    void yamlMergesMultiDocumentsAndAcceptsRootList() {
        PropertySource multi = parse("yaml", "server:\n  port: 8080\n---\nserver:\n  host: localhost\n");
        assertEquals(8080, multi.getInteger("server.port"), "第一份文档必须保留");
        assertEquals("localhost", multi.getString("server.host"), "后一份文档必须合并进来");

        PropertySource fromList = parse("yaml", "- name: a\n- name: b\n");
        assertNotNull(fromList.getProperty("name"), "根是列表时必须解析成多属性源，不能整份丢弃");
        assertEquals("b", fromList.toMap().get("name"), "toMap 必须按后出现者覆盖合并列表项");

        PropertySource tagged = parse("yaml", "!!java.net.URL \"http://probe\"\n");
        assertTrue(tagged.toMap().isEmpty(), "全局 !!类 标签必须被 SafeConstructor 拒绝，实际 " + tagged.toMap());
    }

    @Test
    void dotenvKeepsKeysAndDecodesQuotes() {
        String text = "# 注释\n"
                + "PLAIN=value\n"
                + "export EXPORTED=1\n"
                + "SINGLE='a # b'\n"
                + "DOUBLE=\"line1\\nline2\"\n"
                + "URL=http://a#b\n"
                + "EMPTY=\n"
                + "PLAIN=last\n";
        PropertySource source = parse("dotenv", text);

        assertEquals("last", source.getString("PLAIN"), "重复键必须以后一次为准");
        assertEquals("1", source.getString("EXPORTED"), "export 前缀必须被忽略");
        assertEquals("a # b", source.getString("SINGLE"), "单引号是字面量，注释符不得被截断");
        assertEquals("line1\nline2", source.getString("DOUBLE"), "双引号必须解转义");
        assertEquals("http://a#b", source.getString("URL"), "紧邻字符的 # 不是注释");
        assertEquals("", source.getString("EMPTY"), "空值必须解析为空串");
    }

    @Test
    void propertiesXmlUsesJdkFormat() {
        String text = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE properties SYSTEM \"http://java.sun.com/dtd/properties.dtd\">\n"
                + "<properties><entry key=\"server.port\">8080</entry>"
                + "<entry key=\"app.name\">demo</entry>"
                + "<entry key=\"app.desc\">中文说明</entry></properties>";
        PropertySource source = parse("properties-xml", text);
        assertEquals(8080, source.getInteger("server.port"));
        assertEquals("demo", source.getString("app.name"));
        assertEquals("中文说明", source.getString("app.desc"),
                "XML 载体按 XML 声明解码，中文不受 properties 的 ISO-8859-1 限制");
    }

    @Test
    void tomlFlattensSectionKeys() {
        PropertySource source = parse("toml", "title = \"demo\"\n[server]\nport = 8080\n");
        Map<String, Object> map = source.toMap();
        assertEquals("demo", map.get("title"));
        assertEquals(8080, map.get("server.port"),
                "TOML 区段必须展开为点分键，实际 " + map);
        assertEquals(8080, source.getInteger("server.port"),
                "扁平点分键同样必须能按点号路径取值");
    }

    @Test
    void iniMapsSectionsToDottedKeys() {
        String text = "# 顶层注释\n"
                + "app.name = demo\n"
                + "; 另一种注释\n"
                + "[server]\n"
                + "port = 8080\n"
                + "host: localhost   ; 行内注释\n"
                + "desc = \"含 ; 与 # 的引号值\"\n"
                + "url = http://a/b#c\n"
                + "note = 第一段\\\n"
                + "第二段\n"
                + "[server.pool]\n"
                + "size = 10\n"
                + "size = 20\n";
        PropertySource source = parse("ini", text);

        assertEquals("demo", source.getString("app.name"), "无节键必须保留原键名");
        assertEquals(8080, source.getInteger("server.port"), "节名必须作为前缀拼进键");
        assertEquals("localhost", source.getString("server.host"), "行内注释必须被去掉");
        assertEquals("含 ; 与 # 的引号值", source.getString("server.desc"), "引号内的注释符不得被截断");
        assertEquals("http://a/b#c", source.getString("server.url"), "紧邻字符的 # 不是注释");
        assertEquals("第一段第二段", source.getString("server.note"), "行尾反斜杠必须续行");
        assertEquals(20, source.getInteger("server.pool.size"), "重复键必须以后一次为准");

        Map<String, Object> map = source.toMap();
        Object group = map.get("server");
        assertTrue(group instanceof Map, "节必须展开为分组 Map，实际 " + group);
        assertEquals("8080", ((Map<?, ?>) group).get("port"), "分组内取值必须保持字符串原样");
        Object nested = ((Map<?, ?>) group).get("pool");
        assertTrue(nested instanceof Map, "多级节必须形成嵌套分组，实际 " + nested);
        assertEquals("20", ((Map<?, ?>) nested).get("size"));
        assertTrue(source.getProperty("server.pool") instanceof Map, "分组本身必须可整体取出");
    }

    @Test
    void emptyIniIsAnEmptySourceNotAFailure() {
        PropertySource source = parse("ini", "\n\n; 只有注释\n");
        assertNotSame(PropertySource.EMPTY, source, "空文件是合法输入，不得当成解析失败");
        assertTrue(source.toMap().isEmpty(), "空文件必须解析出空属性源，实际 " + source.toMap());
    }

    @Test
    void parseKeepsCallerStreamOpen() {
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream stream = new ByteArrayInputStream("{\"a\": 1}".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() {
                closed.set(true);
            }
        };
        ConfigParser parser = ServiceProvider.of(ConfigParser.class).getExtension("json");
        assertNotNull(parser, "json 解析器必须可 SPI 取到");
        assertEquals(1, parser.parse("mem-json", stream).getInteger("a"));
        assertFalse(closed.get(), "解析不得关闭调用方传入的流");
    }

    @Test
    void xmlParsesElementsAsNestedGroups() {
        PropertySource source = parse("xml",
                "<config><server><port>8080</port><pool><size>10</size></pool></server></config>");
        assertEquals(8080, source.getInteger("server.port"), "元素必须展开为嵌套结构");
        assertTrue(source.getProperty("server") instanceof Map, "元素节点必须可整体当分组取出");
        assertEquals(10, source.getInteger("server.pool.size"));
    }

    @Test
    void xmlRejectsExternalEntities(@TempDir Path tempDir) throws IOException {
        Path secret = tempDir.resolve("xxe-secret.txt");
        Files.writeString(secret, "XXE_MARKER_42");
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE config [<!ENTITY xxe SYSTEM \"" + secret.toUri() + "\">]>\n"
                + "<config><app><name>&xxe;</name></app></config>";
        Object name = parse("xml", xml).getProperty("app.name");
        assertFalse(name != null && String.valueOf(name).contains("XXE_MARKER_42"),
                "外部实体必须被拒绝，实际读到 " + name);
    }
}
