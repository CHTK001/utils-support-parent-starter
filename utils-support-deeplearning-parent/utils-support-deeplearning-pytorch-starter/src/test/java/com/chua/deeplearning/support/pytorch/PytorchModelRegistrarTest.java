package com.chua.deeplearning.support.pytorch;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：PyTorch 模型注册器。
 */
class PytorchModelRegistrarTest {

    @Test
    void spiDiscoveryExposesPytorchRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("PYTORCH"),
                "SPI 必须暴露 PYTORCH 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("pytorch");
        assertNotNull(registrar);
        assertEquals(PytorchModelRegistrar.class, registrar.getClass());
    }

    @Test
    void registersFiftySevenPytorchModels() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("pytorch").register(new ModelRegistry());

        assertEquals(56L, ModelRegistry.getAll().stream()
                .filter(e -> e.relativePath() != null && e.relativePath().startsWith("pytorch/"))
                .count(), "PyTorch 本地目录应为 56 个模型（远程模式不占本地路径）");

        for (String id : List.of("pytorch-resnet18", "pytorch-mobilenet-v2", "pytorch-yolov5s",
                "pytorch-yolov8n", "pytorch-insightface", "pytorch-midas-depth",
                "pytorch-bge-embedding", "wevisdoc-layout")) {
            assertNotNull(ModelRegistry.get(id), "PyTorch 模型必须登记: " + id);
        }

        ModelRegistry.Entry remote = ModelRegistry.get("wevisdoc-layout-remote");
        assertNotNull(remote, "远程模式模型必须登记");
        assertEquals("com.chua.deeplearning.support.pytorch.layout.WevisdocRemoteTranslator",
                remote.translatorClassName());
        assertNull(remote.relativePath(), "远程模式不占本地模型路径");
        assertEquals(ImageDetector.class, remote.capabilityInterface());

        ModelRegistry.Entry resnet = ModelRegistry.get("pytorch-resnet18");
        assertEquals("com.chua.deeplearning.support.pytorch.classification.PytorchImageNetClassificationTranslator",
                resnet.translatorClassName());
        assertEquals(Image.class, resnet.inputType());
        assertEquals(Classifications.class, resnet.outputType());
        assertEquals(ImageClassifier.class, resnet.capabilityInterface());
        assertEquals("pytorch/classification/resnet18.pt", resnet.relativePath());

        ModelRegistry.Entry yolo = ModelRegistry.get("pytorch-yolov5s");
        assertEquals(ImageDetector.class, yolo.capabilityInterface(), "YOLO 属于检测能力");
        assertEquals(DetectedObjects.class, yolo.outputType());
        assertEquals("pytorch/detection/yolov5s.pt", yolo.relativePath());
    }
}
