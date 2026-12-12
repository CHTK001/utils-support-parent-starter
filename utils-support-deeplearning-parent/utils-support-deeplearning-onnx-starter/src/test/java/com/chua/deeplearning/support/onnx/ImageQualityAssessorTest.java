package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.image.ImageQualityAssessor;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageQualityAssessor} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code ImageQualityAssessor.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实评估需已下载图像质量模型权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code assess} 显式抛 {@code IllegalStateException} 而不是返回伪造质量分。
 * 注册表另含 LAPLACIAN 纯内存实现（无需权重），本类只核对注册，不断言其评估
 * 以免与 ONNX 权重路径混淆。</p>
 */
class ImageQualityAssessorTest {

    @Test
    void onnxImageQualityAssessorIsRegistered() {
        Set<String> names = ServiceProvider.of(ImageQualityAssessor.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        assertTrue(names.contains("LAPLACIAN"), "注册表必须含 LAPLACIAN，实际 " + names);
        ImageQualityAssessor assessor = ImageQualityAssessor.create("onnx", "");
        assertNotNull(assessor);
        assertEquals(OnnxImageQualityAssessor.class, assessor.getClass());
    }

    @Test
    void assessWithoutModelFailsExplicitly() {
        ImageQualityAssessor assessor = ImageQualityAssessor.create("onnx", "");
        assertNotNull(assessor);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> assessor.assess(new byte[]{1, 2, 3}),
                "未指定模型时评估必须显式失败，不得返回伪造质量分");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
