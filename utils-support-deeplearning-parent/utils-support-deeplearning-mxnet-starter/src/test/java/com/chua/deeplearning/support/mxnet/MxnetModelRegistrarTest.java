package com.chua.deeplearning.support.mxnet;

import ai.djl.modality.Classifications;
import ai.djl.modality.cv.Image;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.image.ImageClassifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：MXNet 模型注册器。
 */
class MxnetModelRegistrarTest {

    @Test
    void spiDiscoveryExposesMxnetRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("MXNET"),
                "SPI 必须暴露 MXNET 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("mxnet");
        assertNotNull(registrar);
        assertEquals(MxnetModelRegistrar.class, registrar.getClass());

        int before = ModelRegistry.getAll().size();
        registrar.register(new ModelRegistry());
        assertEquals(before, ModelRegistry.getAll().size(), "重复注册必须幂等");
    }

    @Test
    void registersTwoImageClassifiers() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("mxnet").register(new ModelRegistry());

        assertEquals(2L, ModelRegistry.getAll().stream()
                .filter(e -> e.relativePath() != null && e.relativePath().startsWith("mxnet/"))
                .count(), "MXNet 目录应为 2 个模型");

        ModelRegistry.Entry inception = ModelRegistry.get("mxnet-inceptionv3");
        assertNotNull(inception, "inceptionv3 必须登记");
        assertEquals("com.chua.deeplearning.support.mxnet.translator.InceptionV3ActionTranslator",
                inception.translatorClassName());
        assertEquals(Image.class, inception.inputType());
        assertEquals(Classifications.class, inception.outputType());
        assertEquals(ImageClassifier.class, inception.capabilityInterface());
        assertEquals("mxnet/classification/inceptionv3", inception.relativePath());

        ModelRegistry.Entry vgg16 = ModelRegistry.get("mxnet-vgg16");
        assertNotNull(vgg16, "vgg16 必须登记");
        assertEquals(ImageClassifier.class, vgg16.capabilityInterface());
        assertEquals("mxnet/classification/vgg16", vgg16.relativePath());
    }
}
