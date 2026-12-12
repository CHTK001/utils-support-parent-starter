package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.nlp.TextTranslator;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TextTranslator} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code TextTranslator.create(provider, apiKey)}（内部走
 * SPI {@code getNewExtension}）。真实翻译需已下载模型权重（C 级，本机无权重
 * 时 {@code listModels()} 为空），本类只断言离线可证结论：注册表、SPI 取到
 * 实现类、未 {@code .model(...)} 指定模型时 {@code translate} 显式抛
 * {@code IllegalStateException} 而不是静默返回原文冒充翻译成功。</p>
 */
class TextTranslatorTest {

    @Test
    void onnxTranslatorIsRegistered() {
        Set<String> names = ServiceProvider.of(TextTranslator.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        TextTranslator translator = TextTranslator.create("onnx", "");
        assertNotNull(translator);
        assertEquals(OnnxTextTranslator.class, translator.getClass());
    }

    @Test
    void translateWithoutModelFailsExplicitly() {
        TextTranslator translator = TextTranslator.create("onnx", "");
        assertNotNull(translator);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> translator.translate("hello"),
                "未指定模型时翻译必须显式失败，不得静默返回原文冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
