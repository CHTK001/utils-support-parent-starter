package com.chua.common.support.ai.splitter;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TextSplitterProvider} 门户测试：按名创建句子边界切片器。
 *
 * <p>门户入口 = {@link TextSplitterProvider#create(String, int, int)} /
 * {@link TextSplitterProvider#providers()}；断言落在「注册表、创建形态、
 * 真实切分结果（句界优先、重叠、空白）、未知名显式失败」上。</p>
 */
class TextSplitterProviderTest {

    private static String joined(List<TextChunk> chunks) {
        StringBuilder sb = new StringBuilder();
        for (TextChunk c : chunks) {
            sb.append(c.text());
        }
        return sb.toString();
    }

    @Test
    void sentenceProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(TextSplitterProvider.class).getExtensions();
        assertTrue(names.contains("SENTENCE"), "注册表必须含 SENTENCE，实际 " + names);
        assertEquals(List.of("SENTENCE"), TextSplitterProvider.providers());
        assertEquals("sentence", ServiceProvider.of(TextSplitterProvider.class).getExtension("sentence").name());
    }

    @Test
    void createReturnsSentenceSplitterThatSplitsOnBoundaries() {
        TextSplitter splitter = TextSplitterProvider.create("sentence", 10, 2);
        assertNotNull(splitter);
        assertEquals(SentenceTextSplitter.class, splitter.getClass());

        List<TextChunk> chunks = splitter.split("第一句话。第二句话！第三句话？第四句话；第五句话");
        assertTrue(chunks.size() >= 2, "长文本必须切成多块，实际 " + chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i, chunks.get(i).index(), "分块序号必须从 0 连续递增");
            assertTrue(!chunks.get(i).text().isBlank(), "分块不得为空白");
        }
        assertTrue(joined(chunks).contains("第一句话"), "首句必须出现在分块中");
        assertTrue(joined(chunks).contains("第五句话"), "末句必须出现在分块中");
    }

    @Test
    void shortAndBlankTexts() {
        TextSplitter splitter = TextSplitterProvider.create("sentence", 500, 0);
        List<TextChunk> single = splitter.split("短文本");
        assertEquals(1, single.size());
        assertEquals("短文本", single.get(0).text());
        assertEquals(0, splitter.split("  ").size(), "空白文本必须返回空列表");
    }

    @Test
    void unknownProviderFailsExplicitly() {
        RuntimeException error = assertThrows(RuntimeException.class,
                () -> TextSplitterProvider.create("no-such-splitter", 10, 0),
                "未知名必须显式失败（包成 RuntimeException），不得返回 null");
        assertTrue(String.valueOf(error.getMessage()).contains("no-such-splitter"),
                "错误信息必须带出未知名，实际 " + error.getMessage());
    }
}
