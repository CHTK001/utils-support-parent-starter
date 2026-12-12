package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.face.FaceRecognizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FaceRecognizer} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code FaceRecognizer.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实提取/比对需已下载人脸特征模型
 * 权重（C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code extractFeature}/{@code compare}/{@code recognize} 均显式抛
 * {@code IllegalStateException} 点名先指定模型，而不是伪造特征向量。</p>
 */
class FaceRecognizerTest {

    @Test
    void onnxFaceRecognizerIsRegistered() {
        Set<String> names = ServiceProvider.of(FaceRecognizer.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        FaceRecognizer recognizer = FaceRecognizer.create("onnx", "");
        assertNotNull(recognizer);
        assertEquals(OnnxFaceRecognizer.class, recognizer.getClass());
    }

    @Test
    void extractAndCompareWithoutModelFailExplicitly() {
        FaceRecognizer recognizer = FaceRecognizer.create("onnx", "");
        assertNotNull(recognizer);
        IllegalStateException extractThrown = assertThrows(IllegalStateException.class,
                () -> recognizer.extractFeature(new byte[]{1, 2, 3}),
                "未指定模型时提取必须显式失败，不得伪造特征向量");
        assertTrue(extractThrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + extractThrown.getMessage());
        IllegalStateException compareThrown = assertThrows(IllegalStateException.class,
                () -> recognizer.compare(new float[]{1f, 0f}, new float[]{0f, 1f}),
                "未指定模型时比对必须显式失败，不得伪造相似度");
        assertTrue(compareThrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + compareThrown.getMessage());
    }

    @Test
    void recognizeWithoutModelFailsExplicitly() {
        FaceRecognizer recognizer = FaceRecognizer.create("onnx", "");
        assertNotNull(recognizer);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> recognizer.recognize(new byte[]{1, 2, 3}, List.of(new float[]{1f, 0f})),
                "未指定模型时识别必须显式失败，不得返回空结果冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
