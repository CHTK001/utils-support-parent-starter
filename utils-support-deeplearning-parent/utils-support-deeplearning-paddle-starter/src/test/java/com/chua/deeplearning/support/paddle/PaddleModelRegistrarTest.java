package com.chua.deeplearning.support.paddle;

import ai.djl.modality.Classifications;
import ai.djl.modality.cv.Image;
import ai.djl.modality.cv.output.DetectedObjects;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.image.ImageClassifier;
import com.chua.deeplearning.support.image.ImageDetector;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：PaddlePaddle 模型注册器。
 */
class PaddleModelRegistrarTest {

    @Test
    void spiDiscoveryExposesPaddleRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("PADDLE"),
                "SPI 必须暴露 PADDLE 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("paddle");
        assertNotNull(registrar);
        assertEquals(PaddleModelRegistrar.class, registrar.getClass());
    }

    @Test
    void registersFifteenPaddleModels() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("paddle").register(new ModelRegistry());

        assertEquals(15L, ModelRegistry.getAll().stream()
                .filter(e -> e.relativePath() != null && e.relativePath().startsWith("paddle/"))
                .count(), "Paddle 目录应为 15 个模型");

        for (String id : List.of("paddle-animal", "paddle-dishes", "paddle-vehicle", "paddle-pedestrian",
                "paddle-traffic", "paddle-face-detect", "paddle-face-feature", "paddle-face-landmark",
                "paddle-ocr-det", "paddle-ocr-rec", "paddle-ocr-rotate", "paddle-senta",
                "paddle-review", "paddle-lac", "paddle-simnet")) {
            assertNotNull(ModelRegistry.get(id), "Paddle 模型必须登记: " + id);
        }

        ModelRegistry.Entry animal = ModelRegistry.get("paddle-animal");
        assertEquals("com.chua.deeplearning.support.paddle.classification.AnimalTranslator",
                animal.translatorClassName());
        assertEquals(Image.class, animal.inputType());
        assertEquals(Classifications.class, animal.outputType());
        assertEquals(ImageClassifier.class, animal.capabilityInterface());
        assertEquals("paddle/classification/animal", animal.relativePath());

        ModelRegistry.Entry ocr = ModelRegistry.get("paddle-ocr-det");
        assertEquals(ImageDetector.class, ocr.capabilityInterface(), "OCR 检测属于检测能力，不是分类");
        assertEquals(DetectedObjects.class, ocr.outputType());
    }
}
