package com.chua.deeplearning.support.safetensors;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.layout.LayoutDetector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：SafeTensors 版面检测模型注册器。
 */
class SafeTensorModelRegistrarTest {

    @Test
    void spiDiscoveryExposesSafeTensorRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("SAFETENSOR"),
                "SPI 必须暴露 SAFETENSOR 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("safetensor");
        assertNotNull(registrar);
        assertEquals(SafeTensorModelRegistrar.class, registrar.getClass());
    }

    @Test
    void registersThreeLayoutDetectors() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("safetensor").register(new ModelRegistry());

        assertEquals(3L, ModelRegistry.getAll().stream()
                .filter(e -> e.capabilityInterface() == LayoutDetector.class)
                .count(), "SafeTensors 目录应为 3 个版面检测模型");

        ModelRegistry.Entry indra = ModelRegistry.get("indra-layout");
        assertNotNull(indra, "indra-layout 必须登记");
        assertEquals("com.chua.deeplearning.support.safetensors.IndraLayoutTranslator",
                indra.translatorClassName());
        assertEquals(byte[].class, indra.inputType());
        assertEquals(String.class, indra.outputType());
        assertEquals(LayoutDetector.class, indra.capabilityInterface());
        assertEquals("python/indra", indra.relativePath());

        assertNotNull(ModelRegistry.get("oxr-layout"));
        ModelRegistry.Entry detect = ModelRegistry.get("oxr-layout-detect");
        assertNotNull(detect, "oxr-layout-detect 必须登记");
        assertEquals(LayoutDetector.class, detect.capabilityInterface());
        assertEquals("python/oxr", detect.relativePath());
    }
}
