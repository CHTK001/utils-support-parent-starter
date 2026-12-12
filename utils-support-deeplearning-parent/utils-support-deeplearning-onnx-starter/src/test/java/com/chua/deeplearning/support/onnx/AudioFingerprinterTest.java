package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.audio.AudioFingerprinter;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AudioFingerprinter} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code AudioFingerprinter.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实指纹提取需已下载 wav2vec2 等
 * 模型权重（C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线
 * 可证结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code extract} 显式抛 {@code IllegalStateException} 而不是返回空向量。</p>
 */
class AudioFingerprinterTest {

    @Test
    void onnxFingerprinterIsRegistered() {
        Set<String> names = ServiceProvider.of(AudioFingerprinter.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        AudioFingerprinter fingerprinter = AudioFingerprinter.create("onnx", "");
        assertNotNull(fingerprinter);
        assertEquals(OnnxAudioFingerprinter.class, fingerprinter.getClass());
    }

    @Test
    void extractWithoutModelFailsExplicitly() {
        AudioFingerprinter fingerprinter = AudioFingerprinter.create("onnx", "");
        assertNotNull(fingerprinter);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> fingerprinter.extract(Path.of("probe.wav")),
                "未指定模型时提取必须显式失败，不得返回空向量冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
