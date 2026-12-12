package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.audio.SpeakerDiarizer;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpeakerDiarizer} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code SpeakerDiarizer.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实分离需已下载 pyannote 等模型
 * 权重（C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code diarize} 显式抛 {@code IllegalStateException} 而不是返回空片段。</p>
 */
class SpeakerDiarizerTest {

    @Test
    void onnxSpeakerDiarizerIsRegistered() {
        Set<String> names = ServiceProvider.of(SpeakerDiarizer.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        SpeakerDiarizer diarizer = SpeakerDiarizer.create("onnx", "");
        assertNotNull(diarizer);
        assertEquals(OnnxSpeakerDiarizer.class, diarizer.getClass());
    }

    @Test
    void diarizeWithoutModelFailsExplicitly() {
        SpeakerDiarizer diarizer = SpeakerDiarizer.create("onnx", "");
        assertNotNull(diarizer);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> diarizer.diarize(new byte[]{1, 2, 3}),
                "未指定模型时分离必须显式失败，不得返回空片段冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
