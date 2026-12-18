package com.chua.shield.support.spi;

import com.chua.shield.support.spi.file.DefaultFileProcessor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShieldSpiTest {

    @Test
    void archiveHandlersAreDiscoveredThroughServiceProvider() {
        List<ShieldArchiveHandler> handlers = ShieldProcessors.archiveHandlers();

        List<String> names = handlers.stream().map(ShieldArchiveHandler::name).toList();
        for (String expected : List.of("spring-boot", "quarkus", "micronaut", "vertx", "war",
                "osgi", "directory", "jar")) {
            assertTrue(names.contains(expected), "缺少归档处理器 " + expected + "，实际=" + names);
        }
        assertEquals("spring-boot", names.get(0), "Spring Boot 优先级最高");
        assertEquals("jar", names.get(names.size() - 1), "普通 jar 兜底优先级最低");
        for (int i = 1; i < handlers.size(); i++) {
            assertTrue(handlers.get(i - 1).order() >= handlers.get(i).order(), "必须按 order 降序排列");
        }
    }

    @Test
    void fallbackIndexDiscoveryWorksWithoutServiceProvider() {
        // 独立 CLI jar 不含 common-starter 时走 loadFromIndexes，必须发现同一批实现
        Map<String, ShieldArchiveHandler> handlers = ShieldProcessors.loadFromIndexes(ShieldArchiveHandler.class);
        for (String expected : List.of("JAR", "SPRING-BOOT", "QUARKUS", "MICRONAUT", "VERTX", "WAR",
                "OSGI", "DIRECTORY")) {
            assertTrue(handlers.containsKey(expected), "索引发现缺少处理器 " + expected + "，实际=" + handlers.keySet());
        }
        Map<String, ShieldFileProcessor> processors = ShieldProcessors.loadFromIndexes(ShieldFileProcessor.class);
        for (String expected : List.of("JAVA", "YAML", "PROPERTIES", "JSON", "XML", "HTML", "TEXT", "JAR", "DEFAULT")) {
            assertTrue(processors.containsKey(expected), "索引发现缺少文件处理器 " + expected + "，实际=" + processors.keySet());
        }
        assertEquals(8, handlers.size());
        assertEquals(9, processors.size());
    }

    @Test
    void fileProcessorSwitchesByContentMagicBeforeSuffix() {
        byte[] classMagic = new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0, 0, 0, 65};
        assertEquals("java", ShieldProcessors.fileProcessorFor("META-INF/blob-without-suffix", classMagic).name(),
                "无扩展名的 class 魔数文件必须自动切到 java 处理器");
        assertEquals("default", ShieldProcessors.fileProcessorFor("blob.bin", new byte[]{1, 2, 3}).name());
        assertEquals("yaml", ShieldProcessors.fileProcessorFor("conf/app.yml", "a: 1".getBytes()).name());
    }

    @Test
    void fileProcessorsAreDiscoveredAndRoutedBySuffix() {
        List<String> names = ShieldProcessors.fileProcessorNames();
        for (String expected : List.of("java", "yaml", "properties", "json", "xml", "html", "text", "jar", "default")) {
            assertTrue(names.contains(expected.toUpperCase(java.util.Locale.ROOT)),
                    "缺少文件处理器 " + expected + "，实际=" + names);
        }

        assertEquals("java", ShieldProcessors.fileProcessorFor("demo/Hello.class").name());
        assertEquals("java", ShieldProcessors.fileProcessorFor("src/demo/Hello.java").name());
        assertEquals("yaml", ShieldProcessors.fileProcessorFor("conf/application.yml").name());
        assertEquals("yaml", ShieldProcessors.fileProcessorFor("conf/application.YAML").name());
        assertEquals("properties", ShieldProcessors.fileProcessorFor("conf/app.properties").name());
        assertEquals("json", ShieldProcessors.fileProcessorFor("data/config.json").name());
        assertEquals("xml", ShieldProcessors.fileProcessorFor("mapper/UserMapper.xml").name());
        assertEquals("html", ShieldProcessors.fileProcessorFor("static/index.html").name());
        assertEquals("text", ShieldProcessors.fileProcessorFor("db/schema.sql").name());
        assertEquals("jar", ShieldProcessors.fileProcessorFor("plugins/ext.jar").name());
        assertEquals("default", ShieldProcessors.fileProcessorFor("bin/native.dll").name());
        assertEquals("default", ShieldProcessors.fileProcessorFor("README").name());
    }

    @Test
    void sensitiveProcessorsEncryptWhileDefaultDoesNot() {
        assertTrue(ShieldProcessors.fileProcessorFor("application.yml").sensitive());
        assertTrue(ShieldProcessors.fileProcessorFor("demo/Hello.class").sensitive());
        assertTrue(ShieldProcessors.fileProcessorFor("plugin.jar").sensitive());
        assertFalse(ShieldProcessors.fileProcessorFor("bin/native.dll").sensitive());
        assertNotNull(DefaultFileProcessor.INSTANCE);
    }
}
