package com.chua.common.support.datasearch.usage.spi;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link UsageParser} 门户测试：经 SPI 按名取实现并读取临时用户目录下的真实 JSONL 文件。
 *
 * <p>离线口径：只写临时目录夹具，不读本机用户目录、不发网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class UsageParserTest {

    /**
     * kimi：StatusUpdate 的 token_usage 并回全量输入并产出用量。
     */
    @Test
    void kimiStreamsStatusUpdateTokenUsage(@TempDir Path home) throws Exception {
        Path wire = home.resolve(".kimi").resolve("sessions").resolve("ws").resolve("s1").resolve("wire.jsonl");
        Files.createDirectories(wire.getParent());
        String line = "{\"message\":{\"type\":\"StatusUpdate\",\"payload\":{"
                + "\"message_id\":\"m1\",\"token_usage\":{\"input_other\":100,\"output\":50,"
                + "\"input_cache_read\":20,\"input_cache_creation\":5}}},"
                + "\"timestamp\":1787546545.09}";
        Files.writeString(wire, line + "\n", StandardCharsets.UTF_8);

        UsageParser parser = ServiceProvider.of(UsageParser.class)
                .getNewExtension("kimi", home.toString());
        assertNotNull(parser, "SPI kimi 应按用户目录参数实例化");
        List<AiUsage> usages = parser.streamAll().collectList().block();
        assertNotNull(usages, "用量流必须可消费");
        assertEquals(1, usages.size(), "同一 message_id 只产出一条用量");
        AiUsage usage = usages.get(0);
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
    void claudeCodeStreamsAssistantUsage(@TempDir Path home) throws Exception {
        Path file = home.resolve(".claude").resolve("projects").resolve("demo").resolve("session.jsonl");
        Files.createDirectories(file.getParent());
        String line = "{\"type\":\"assistant\",\"timestamp\":\"2026-01-01T00:00:00Z\","
                + "\"message\":{\"role\":\"assistant\",\"id\":\"msg1\","
                + "\"model\":\"claude-sonnet-4-5\",\"stop_reason\":\"end_turn\","
                + "\"usage\":{\"input_tokens\":100,\"output_tokens\":50,"
                + "\"cache_read_input_tokens\":10,\"cache_creation_input_tokens\":5}}}";
        Files.writeString(file, line + "\n", StandardCharsets.UTF_8);

        UsageParser parser = ServiceProvider.of(UsageParser.class)
                .getNewExtension("claude-code", home.toString());
        assertNotNull(parser, "SPI claude-code 应按用户目录参数实例化");
        List<AiUsage> usages = parser.streamAll().collectList().block();
        assertNotNull(usages, "用量流必须可消费");
        assertEquals(1, usages.size(), "assistant 用量行应解析成功");
        AiUsage usage = usages.get(0);
        assertEquals("anthropic", usage.getProvider());
        assertEquals("msg1", usage.getRequestId());
        assertEquals("end_turn", usage.getFinishReason());
        assertEquals(100, usage.getInputTokens().intValue());
        assertEquals(50, usage.getOutputTokens().intValue());
        assertEquals(150, usage.getTotalTokens().intValue(), "总量应为输入 + 输出");
    }
}
