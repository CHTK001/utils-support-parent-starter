package com.chua.deeplearning.support.onnx;

import ai.djl.modality.Classifications;
import ai.djl.modality.cv.Image;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.image.ActionDetector;
import com.chua.deeplearning.support.image.ImageClassifier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：ONNX 模型注册器（目录规模最大的实现）。
 *
 * <p>只断言门户可见结果：目录规模、代表模型的翻译器/能力/相对路径，以及全目录
 * 条目的自洽性（翻译器、能力、相对路径齐全）。不逐条锁死 200+ 个模型 ID，
 * 避免新增模型时用例变成无意义的快照。</p>
 */
class OnnxModelRegistrarTest {

    @Test
    void spiDiscoveryExposesOnnxRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("ONNX"),
                "SPI 必须暴露 ONNX 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("onnx");
        assertNotNull(registrar);
        assertEquals(OnnxModelRegistrar.class, registrar.getClass());
    }

    @Test
    void registersFullOnnxCatalog() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("onnx").register(new ModelRegistry());

        assertTrue(ModelRegistry.getAll().size() >= 200,
                "ONNX 目录应至少登记 200 个模型，实际 " + ModelRegistry.getAll().size());

        ModelRegistry.Entry action = ModelRegistry.get("common-action");
        assertNotNull(action, "通用动作识别模型必须登记");
        assertEquals("com.chua.deeplearning.support.onnx.action.CommonActionTranslator",
                action.translatorClassName());
        assertEquals(Image.class, action.inputType());
        assertEquals(Classifications.class, action.outputType());
        assertEquals(ImageClassifier.class, action.capabilityInterface());
        assertEquals("vision/action/common/action.onnx", action.relativePath());

        ModelRegistry.Entry c3d = ModelRegistry.get("c3d-action-detection");
        assertNotNull(c3d, "C3D 动作检测模型必须登记");
        assertEquals(byte[].class, c3d.inputType());
        assertEquals(List.class, c3d.outputType());
        assertEquals(ActionDetector.class, c3d.capabilityInterface());

        // 目录自洽性：除「只登记权重元数据、由外部运行时驱动」的模型外，每条都必须有翻译器；
        // 所有条目都必须能定位到模型（本地相对路径或下载地址至少其一）。
        List<String> metadataOnly = List.of("parakeet-v3", "whisper-tiny", "sensevoice",
                "mms-tts-eng", "pocket-tts", "vits-icefall-zh");
        for (ModelRegistry.Entry entry : ModelRegistry.getAll()) {
            assertNotNull(entry.capabilityInterface(), "缺少能力接口: " + entry.modelId());
            assertTrue(entry.relativePath() != null || entry.downloadUrl() != null,
                    "模型既无本地路径也无下载地址，无法定位: " + entry.modelId());
            if (!metadataOnly.contains(entry.modelId())) {
                assertNotNull(entry.translatorClassName(), "缺少翻译器: " + entry.modelId());
            }
            assertEquals(entry, ModelRegistry.get(entry.modelId()));
        }
    }
}
