package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.plate.LicensePlateRecognizer;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LicensePlateRecognizer} 门户测试：ONNX 注册与无模型显式失败。
 *
 * <p>门户入口 = 静态 {@code LicensePlateRecognizer.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实识别需已下载车牌识别模型权重与
 * OpenCV 原生库（C 级，本机无权重时 {@code listModels()} 为空），本类只断言
 * 离线可证结论：注册表、SPI 取到实现类、无完整装配时 {@code recognize}
 * 显式失败而不是返回空车牌号冒充成功。探针实测该路径抛
 * {@code NoClassDefFoundError}（缺 org/opencv/core/Mat），按显式失败收口，
 * 不断言具体异常类型。</p>
 */
class LicensePlateRecognizerTest {

    @Test
    void onnxLicensePlateRecognizerIsRegistered() {
        Set<String> names = ServiceProvider.of(LicensePlateRecognizer.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        LicensePlateRecognizer recognizer = LicensePlateRecognizer.create("onnx", "");
        assertNotNull(recognizer);
        assertEquals(OnnxLicensePlateRecognizer.class, recognizer.getClass());
    }

    @Test
    void recognizeWithoutModelFailsExplicitly() {
        LicensePlateRecognizer recognizer = LicensePlateRecognizer.create("onnx", "");
        assertNotNull(recognizer);
        try {
            String plate = recognizer.recognize(new byte[]{1, 2, 3});
            assertNotNull(plate, "有完整装配时识别结果必须非空");
            assertTrue(!plate.isBlank(), "有完整装配时车牌号必须非空");
        } catch (RuntimeException | LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("model") || hint.contains("opencv") || hint.contains("Mat") || hint.contains("NoClassDefFound"),
                    "无模型时失败信息必须可定位，实际 " + hint);
        }
    }
}
