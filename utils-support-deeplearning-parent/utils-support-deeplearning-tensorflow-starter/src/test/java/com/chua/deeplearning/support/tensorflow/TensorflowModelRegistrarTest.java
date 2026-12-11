package com.chua.deeplearning.support.tensorflow;

import ai.djl.modality.Classifications;
import ai.djl.modality.cv.Image;
import ai.djl.modality.cv.output.DetectedObjects;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.image.ImageClassifier;
import com.chua.deeplearning.support.image.ImageDetector;
import com.chua.deeplearning.support.image.ImageEnhancer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：TensorFlow 模型注册器。
 */
class TensorflowModelRegistrarTest {

    @Test
    void spiDiscoveryExposesTensorflowRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("TENSORFLOW"),
                "SPI 必须暴露 TENSORFLOW 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("tensorflow");
        assertNotNull(registrar);
        assertEquals(TensorflowModelRegistrar.class, registrar.getClass());
    }

    @Test
    void registersClassificationDetectionAndEnhancement() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("tensorflow").register(new ModelRegistry());

        assertEquals(3L, ModelRegistry.getAll().stream()
                .filter(e -> e.relativePath() != null && e.relativePath().startsWith("tensorflow/"))
                .count(), "TensorFlow 目录应为 3 个模型");

        ModelRegistry.Entry mobilenet = ModelRegistry.get("tf-mobilenet");
        assertNotNull(mobilenet);
        assertEquals("com.chua.deeplearning.support.tensorflow.classification.MobilenetClassificationTranslator",
                mobilenet.translatorClassName());
        assertEquals(Image.class, mobilenet.inputType());
        assertEquals(Classifications.class, mobilenet.outputType());
        assertEquals(ImageClassifier.class, mobilenet.capabilityInterface());
        assertEquals("tensorflow/classification/mobilenet", mobilenet.relativePath());

        ModelRegistry.Entry detection = ModelRegistry.get("tf-object-detection");
        assertEquals(ImageDetector.class, detection.capabilityInterface());
        assertEquals(DetectedObjects.class, detection.outputType());

        ModelRegistry.Entry sr = ModelRegistry.get("tf-super-resolution");
        assertEquals(ImageEnhancer.class, sr.capabilityInterface(), "超分属于图像增强能力");
        assertEquals(Image.class, sr.inputType());
        assertEquals(Image.class, sr.outputType());
    }
}
