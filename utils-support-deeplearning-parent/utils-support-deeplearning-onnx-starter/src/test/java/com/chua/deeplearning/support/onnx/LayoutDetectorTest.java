package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.layout.LayoutDetector;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LayoutDetector} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code LayoutDetector.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实检测需已下载版面模型权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code detect} 显式抛 {@code IllegalStateException} 而不是返回空区域。</p>
 */
class LayoutDetectorTest {

    @Test
    void onnxLayoutDetectorIsRegistered() {
        Set<String> names = ServiceProvider.of(LayoutDetector.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        LayoutDetector detector = LayoutDetector.create("onnx", "");
        assertNotNull(detector);
        assertEquals(OnnxLayoutDetector.class, detector.getClass());
    }

    @Test
    void detectWithoutModelFailsExplicitly() {
        LayoutDetector detector = LayoutDetector.create("onnx", "");
        assertNotNull(detector);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> detector.detect(new byte[]{1, 2, 3}),
                "未指定模型时检测必须显式失败，不得返回空区域冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
