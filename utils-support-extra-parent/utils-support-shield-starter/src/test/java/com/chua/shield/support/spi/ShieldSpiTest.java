package com.chua.shield.support.spi;

import com.chua.shield.support.spi.file.DefaultFileProcessor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShieldSpiTest {

    @Test
    void archiveHandlersAreDiscoveredThroughServiceProvider() {
        List<ShieldArchiveHandler> handlers = ShieldProcessors.archiveHandlers();

        List<String> names = handlers.stream().map(ShieldArchiveHandler::name).toList();
        assertTrue(names.contains("jar"), "普通 jar 处理器必须可发现: " + names);
        assertTrue(names.contains("spring-boot"), "Spring Boot 处理器必须可发现: " + names);
        assertEquals("spring-boot", names.get(0), "Spring Boot 优先级必须高于普通 jar");
        assertTrue(handlers.get(0).order() > handlers.get(handlers.size() - 1).order());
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
