package com.chua.common.support.datasearch.usage.spi;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.datasearch.usage.spi.impl.ClaudeCodeUsageParser;
import com.chua.common.support.datasearch.usage.spi.impl.KimiUsageParser;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link UsageParser} 门户测试：注册表与索引一致性，以及单行解析行为的
 * 代表用例（kimi StatusUpdate / claude-code assistant 行）。
 *
 * <p>离线口径：只做注册表比对与构造 JSON 行解析，不读本机文件、不发网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class UsageParserTest {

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
     * kimi：StatusUpdate 的 token_usage 并回全量输入并产出用量。
     */
    @Test
    void kimiParseLineMapsStatusUpdate() throws Exception {
        KimiUsageParser parser = new KimiUsageParser();
        String line = "{\"message\":{\"type\":\"StatusUpdate\",\"payload\":{"
                + "\"message_id\":\"m1\",\"token_usage\":{\"input_other\":100,\"output\":50,"
                + "\"input_cache_read\":20,\"input_cache_creation\":5}}},"
                + "\"timestamp\":1787546545.09}";

        Method method = KimiUsageParser.class.getDeclaredMethod("parseLine",
                String.class, String.class, Set.class);
        method.setAccessible(true);
        AiUsage usage = (AiUsage) method.invoke(parser, line, "kimi-for-coding", new HashSet<>());

        assertNotNull(usage, "有效 StatusUpdate 应解析出用量");
        assertEquals("kimi", usage.getProvider());
        assertEquals("kimi-for-coding", usage.getModel());
        assertEquals("m1", usage.getRequestId());
        assertEquals(125, usage.getInputTokens().intValue(), "输入应并回两段缓存");
        assertEquals(50, usage.getOutputTokens().intValue());
        assertEquals(175, usage.getTotalTokens().intValue(), "总量应为输入 + 输出");
        assertEquals(20, usage.getCacheTokens().intValue(), "缓存命中应取 read 段");
    }

    /**
     * claude-code：assistant 行带非零 usage 时解析出用量。
     */
    @Test
    void claudeCodeParseLineSafeMapsAssistantLine() throws Exception {
        ClaudeCodeUsageParser parser = new ClaudeCodeUsageParser();
        String line = "{\"type\":\"assistant\",\"timestamp\":\"2026-01-01T00:00:00Z\","
                + "\"message\":{\"role\":\"assistant\",\"id\":\"msg1\","
                + "\"model\":\"claude-sonnet-4-5\",\"stop_reason\":\"end_turn\","
                + "\"usage\":{\"input_tokens\":100,\"output_tokens\":50,"
                + "\"cache_read_input_tokens\":10,\"cache_creation_input_tokens\":5}}}";

        Method method = ClaudeCodeUsageParser.class.getDeclaredMethod("parseLineSafe",
                String.class, long[].class);
        method.setAccessible(true);
        Optional<?> result = (Optional<?>) method.invoke(parser, line, new long[]{0L});

        assertTrue(result.isPresent(), "assistant 用量行应解析成功");
        AiUsage usage = (AiUsage) result.get();
        assertEquals("anthropic", usage.getProvider());
        assertEquals("msg1", usage.getRequestId());
        assertEquals("end_turn", usage.getFinishReason());
        assertEquals(100, usage.getInputTokens().intValue());
        assertEquals(50, usage.getOutputTokens().intValue());
        assertEquals(150, usage.getTotalTokens().intValue(), "总量应为输入 + 输出");
    }

    /**
     * 读取 SPI 索引中的实现类全限定名。
     *
     * @return 实现类名集合
     */
    private static Set<String> indexedClasses() {
        try (var in = UsageParserTest.class.getResourceAsStream(INDEX)) {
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
