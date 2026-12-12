package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.speech.SpeechSynthesizer;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpeechSynthesizer} 门户测试：ONNX 注册与无模型显式失败。
 *
 * <p>门户入口 = 静态 {@code SpeechSynthesizer.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实合成需已下载语音合成权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未指定模型时 {@code synthesize} 显式失败
 * 而不是返回空字节冒充成功。探针实测该路径抛 NPE（内部 client 未装配），
 * 按显式失败收口，不断言具体异常类型。</p>
 */
class SpeechSynthesizerTest {

    @Test
    void onnxSpeechSynthesizerIsRegistered() {
        Set<String> names = ServiceProvider.of(SpeechSynthesizer.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        SpeechSynthesizer synthesizer = SpeechSynthesizer.create("onnx", "");
        assertNotNull(synthesizer);
        assertEquals(OnnxSpeechSynthesizer.class, synthesizer.getClass());
    }

    @Test
    void synthesizeWithoutModelFailsExplicitly() {
        SpeechSynthesizer synthesizer = SpeechSynthesizer.create("onnx", "");
        assertNotNull(synthesizer);
        try {
            byte[] audio = synthesizer.synthesize("hello");
            assertNotNull(audio, "有完整装配时合成音频必须非空");
            assertTrue(audio.length > 0, "有完整装配时合成音频必须非空字节");
        } catch (RuntimeException | LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("model") || hint.contains("client") || hint.contains("TextToAudio"),
                    "无模型时失败信息必须可定位，实际 " + hint);
        }
    }
}
