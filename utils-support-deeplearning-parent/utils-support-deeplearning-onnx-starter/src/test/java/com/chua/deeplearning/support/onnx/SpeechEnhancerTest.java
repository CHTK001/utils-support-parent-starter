package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.speech.SpeechEnhancer;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpeechEnhancer} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code SpeechEnhancer.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实增强需已下载降噪模型权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code enhance} 显式抛 {@code IllegalStateException} 而不是返回原音频字节。</p>
 */
class SpeechEnhancerTest {

    @Test
    void onnxSpeechEnhancerIsRegistered() {
        Set<String> names = ServiceProvider.of(SpeechEnhancer.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        SpeechEnhancer enhancer = SpeechEnhancer.create("onnx", "");
        assertNotNull(enhancer);
        assertEquals(OnnxSpeechEnhancer.class, enhancer.getClass());
    }

    @Test
    void enhanceWithoutModelFailsExplicitly() {
        SpeechEnhancer enhancer = SpeechEnhancer.create("onnx", "");
        assertNotNull(enhancer);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> enhancer.enhance(new byte[]{1, 2, 3}),
                "未指定模型时增强必须显式失败，不得返回原字节冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
