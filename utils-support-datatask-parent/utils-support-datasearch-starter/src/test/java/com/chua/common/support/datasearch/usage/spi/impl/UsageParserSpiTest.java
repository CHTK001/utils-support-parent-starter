package com.chua.common.support.datasearch.usage.spi.impl;

import com.chua.common.support.datasearch.usage.spi.UsageParser;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link UsageParser} SPI 单元测试：注册表映射、扩展名集合与索引覆盖。
 *
 * <p>离线口径：只做注册表与索引比对，不调用 streamAll（会读本机文件）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class UsageParserSpiTest {

    /**
     * 索引资源路径。
     */
    private static final String INDEX =
            "/META-INF/services/com.chua.common.support.datasearch.usage.spi.UsageParser";

    /**
     * listType 的 SPI 名 -> 实现类映射与索引一致，且可解析。
     */
    @Test
    void listTypeMapsSpiNameToIndexedClass() {
        Map<String, Class<UsageParser>> types = ServiceProvider.of(UsageParser.class).listType();

        assertEquals(indexedClasses(), types.values().stream()
                .map(Class::getName).collect(Collectors.toSet()), "映射实现类应与索引一致");
        for (Map.Entry<String, Class<UsageParser>> e : types.entrySet()) {
            UsageParser resolved = ServiceProvider.of(UsageParser.class).getExtension(e.getKey());
            assertNotNull(resolved, "SPI 名应可解析: " + e.getKey());
            assertEquals(e.getValue(), resolved.getClass(), "SPI 名应映射到索引实现: " + e.getKey());
        }
    }

    /**
     * getExtensions 与注册表键集完全一致。
     */
    @Test
    void getExtensionsExactlyMatchesIndexedNames() {
        Set<String> extensions = ServiceProvider.of(UsageParser.class).getExtensions();
        Set<String> keys = ServiceProvider.of(UsageParser.class).listType().keySet();

        assertEquals(keys, extensions, "扩展名集合应与注册表键集一致");
    }

    /**
     * 索引中的每个解析器都被注册（类集合一致）。
     */
    @Test
    void spiRegistryCoversAllIndexedParsers() {
        Set<String> indexed = indexedClasses();
        Set<String> registered = ServiceProvider.of(UsageParser.class).listType().values()
                .stream().map(Class::getName).collect(Collectors.toSet());

        assertTrue(registered.containsAll(indexed), "索引实现应全部注册");
        assertEquals(indexed.size(), registered.size(), "注册实现数应与索引一致");
    }

    /**
     * 读取 SPI 索引中的实现类全限定名。
     *
     * @return 实现类名集合
     */
    private static Set<String> indexedClasses() {
        try (var in = UsageParserSpiTest.class.getResourceAsStream(INDEX)) {
            assertNotNull(in, "SPI 索引应存在");
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                return reader.lines()
                        .map(String::trim)
                        .filter(line -> !line.isEmpty())
                        .collect(Collectors.toSet());
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取 SPI 索引失败", e);
        }
    }
}
