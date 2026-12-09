package com.chua.common.support.datasearch.usage.spi.impl;

import com.chua.common.support.ai.AiUsage;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用量解析单行逻辑测试：Kimi StatusUpdate 与 Claude Code assistant 行映射。
 *
 * <p>离线口径：直接以构造的 JSON 行经反射调用私有解析方法，不读本机文件。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class UsageParseLogicTest {

    /**
     * Kimi：StatusUpdate 的 token_usage 并回全量输入并产出用量。
     */
    @Test
    void kimiParseLineMapsStatusUpdate() throws Exception {
        KimiUsageParser parser = new KimiUsageParser();
        String line = "{\"message\":{\"type\":\"StatusUpdate\",\"payload\":{"
                + "\"message_id\":\"m1\",\"token_usage\":{\"input_other\":100,\"output\":50,"
                + "\"input_cache_read\":20,\"input_cache_creation\":5}}},"
                + "\"timestamp\":1787546545.09}";

        Method method = KimiUsageParser.class.getDeclaredMethod("parseLine",
                String.class, String.class, java.util.Set.class);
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
     * Claude Code：assistant 行带非零 usage 时解析出用量。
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
        assertEquals("claude-sonnet-4-5", usage.getModel());
        assertEquals("msg1", usage.getRequestId());
        assertEquals("end_turn", usage.getFinishReason());
        assertEquals(100, usage.getInputTokens().intValue());
        assertEquals(50, usage.getOutputTokens().intValue());
        assertEquals(150, usage.getTotalTokens().intValue(), "总量应为输入 + 输出");
    }
}
