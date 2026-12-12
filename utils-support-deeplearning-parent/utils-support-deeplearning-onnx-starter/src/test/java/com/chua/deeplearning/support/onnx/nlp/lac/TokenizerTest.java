package com.chua.deeplearning.support.onnx.nlp.lac;

import com.chua.common.support.language.tokenizer.Tokenizer;
import com.chua.common.support.language.tokenizer.Word;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Tokenizer} 门户测试：lac 实现注册与真实分词。
 *
 * <p>门户入口 = {@code ServiceProvider.of(Tokenizer.class).getExtension("lac")}
 * 与接口静态入口 {@code Tokenizer.segment(...)}。全部断言经门户取实现，
 * 不直接依赖实现类内部。词性与词条边界由 lac 模型决定，只断言通用业务结论：
 * 注册表、默认静态分词非空且拼接等于原文、首词文本来自输入。</p>
 */
class TokenizerTest {

    @Test
    void lacTokenizerIsRegistered() {
        assertTrue(ServiceProvider.of(Tokenizer.class).getExtensions().contains("LAC"),
                "注册表必须含 LAC，实际 " + ServiceProvider.of(Tokenizer.class).getExtensions());
        Tokenizer lac = ServiceProvider.of(Tokenizer.class).getExtension("lac");
        assertNotNull(lac);
        assertEquals(LacTokenizer.class, lac.getClass());
    }

    @Test
    void lacSegmentsRealSentence() {
        Tokenizer lac = ServiceProvider.of(Tokenizer.class).getExtension("lac");
        assertNotNull(lac);
        List<Word> words = lac.segments("我爱北京天安门");
        assertTrue(words.size() > 1, "真实句必须切出多个词条，实际 " + words.size());
        StringBuilder joined = new StringBuilder();
        for (Word word : words) {
            joined.append(word.getWord());
        }
        assertEquals("我爱北京天安门", joined.toString(), "词条拼接必须还原原文");
    }

    @Test
    void staticSegmentUsesDefaultOrFallback() {
        List<Word> words = Tokenizer.segment("我爱北京天安门", "lac");
        assertTrue(words.size() > 1, "静态入口必须真实分词，实际 " + words.size());
        StringBuilder joined = new StringBuilder();
        for (Word word : words) {
            joined.append(word.getWord());
        }
        assertEquals("我爱北京天安门", joined.toString(), "静态入口拼接必须还原原文");
    }
}
