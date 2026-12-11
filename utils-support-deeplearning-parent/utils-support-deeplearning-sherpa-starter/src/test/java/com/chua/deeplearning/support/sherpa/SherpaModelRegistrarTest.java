package com.chua.deeplearning.support.sherpa;

import com.chua.common.support.ai.audio.TextToAudioClient;
import com.chua.common.support.ai.audio.VirtualClient;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：sherpa-onnx 模型注册器。
 *
 * <p>该实现是唯一带开关的注册器：默认不登记任何模型，只有显式打开
 * {@link SherpaModelRegistrar#PROP_REGISTER_MODELS} 才会写入目录。测试在同一用例里
 * 覆盖「默认关闭」与「开关打开后登记 6 个模型」两条业务结论。</p>
 */
class SherpaModelRegistrarTest {

    @Test
    void catalogIsOptInAndRegistersSixModelsWhenEnabled() {
        System.clearProperty(SherpaModelRegistrar.PROP_REGISTER_MODELS);
        try {
            ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
            assertTrue(provider.getExtensions().contains("SHERPA"),
                    "SPI 必须暴露 SHERPA 扩展名，实际 " + provider.getExtensions());
            ModelRegistrar registrar = provider.getExtension("sherpa");
            assertNotNull(registrar);
            assertEquals(SherpaModelRegistrar.class, registrar.getClass());

            // 默认关闭：即使显式调用门户也不登记
            registrar.register(new ModelRegistry());
            assertFalse(ModelRegistry.getAll().stream()
                            .anyMatch(e -> e.modelId().startsWith("sherpa-")),
                    "默认必须不登记 sherpa 模型");

            // 打开开关后，同一门户入口必须登记完整目录
            System.setProperty(SherpaModelRegistrar.PROP_REGISTER_MODELS, "true");
            registrar.register(new ModelRegistry());

            for (String id : List.of("sherpa-offline-sensevoice", "sherpa-offline-paraformer-zh",
                    "sherpa-offline-whisper-tiny", "sherpa-streaming-zipformer-zh-en",
                    "sherpa-streaming-zipformer-zh-14M", "sherpa-tts-vits-zh")) {
                assertNotNull(ModelRegistry.get(id), "开关打开后必须登记模型: " + id);
            }

            // ASR：字节输入 → 文本；TTS：文本输入 → 字节
            ModelRegistry.Entry asr = ModelRegistry.get("sherpa-offline-sensevoice");
            assertEquals(VirtualClient.class, asr.capabilityInterface());
            assertEquals(byte[].class, asr.inputType());
            assertEquals(String.class, asr.outputType());

            ModelRegistry.Entry tts = ModelRegistry.get("sherpa-tts-vits-zh");
            assertEquals(TextToAudioClient.class, tts.capabilityInterface());
            assertEquals(String.class, tts.inputType());
            assertEquals(byte[].class, tts.outputType());
        } finally {
            System.clearProperty(SherpaModelRegistrar.PROP_REGISTER_MODELS);
        }
    }
}
