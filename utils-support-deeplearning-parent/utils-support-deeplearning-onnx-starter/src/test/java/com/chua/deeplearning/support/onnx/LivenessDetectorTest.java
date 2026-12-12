package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.liveness.LivenessDetector;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LivenessDetector} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code LivenessDetector.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实判定需已下载活体模型权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code isLive} 显式抛 {@code IllegalStateException} 而不是返回
 * {@code false} 冒充已判定非活体。</p>
 */
class LivenessDetectorTest {

    @Test
    void onnxLivenessDetectorIsRegistered() {
        Set<String> names = ServiceProvider.of(LivenessDetector.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        LivenessDetector detector = LivenessDetector.create("onnx", "");
        assertNotNull(detector);
        assertEquals(OnnxLivenessDetector.class, detector.getClass());
    }

    @Test
    void isLiveWithoutModelFailsExplicitly() {
        LivenessDetector detector = LivenessDetector.create("onnx", "");
        assertNotNull(detector);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> detector.isLive(new byte[]{1, 2, 3}),
                "未指定模型时判定必须显式失败，不得返回 false 冒充已判定");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
