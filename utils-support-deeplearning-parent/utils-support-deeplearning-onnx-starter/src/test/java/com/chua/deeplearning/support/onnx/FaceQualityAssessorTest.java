package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.face.FaceQualityAssessor;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FaceQualityAssessor} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code FaceQualityAssessor.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实评估需已下载人脸质量模型权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code assess} 显式抛 {@code IllegalStateException} 而不是返回伪造质量分。</p>
 */
class FaceQualityAssessorTest {

    @Test
    void onnxFaceQualityAssessorIsRegistered() {
        Set<String> names = ServiceProvider.of(FaceQualityAssessor.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        FaceQualityAssessor assessor = FaceQualityAssessor.create("onnx", "");
        assertNotNull(assessor);
        assertEquals(OnnxFaceQualityAssessor.class, assessor.getClass());
    }

    @Test
    void assessWithoutModelFailsExplicitly() {
        FaceQualityAssessor assessor = FaceQualityAssessor.create("onnx", "");
        assertNotNull(assessor);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> assessor.assess(new byte[]{1, 2, 3}),
                "未指定模型时评估必须显式失败，不得返回伪造质量分");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
