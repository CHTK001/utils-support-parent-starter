package com.chua.deeplearning.support.audio;

import com.chua.common.support.ai.audio.VirtualClient;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：CLI ASR 模型注册器。
 *
 * <p>门户是调用方真正使用的入口——{@link ServiceProvider#of(Class)} 取出实现并
 * {@link ModelRegistrar#register(ModelRegistry)} 把模型目录写进 {@link ModelRegistry}。
 * 本类不测内部 {@code registerAll}，只断言门户可见的业务结果。</p>
 */
class CliAsrModelRegistrarTest {

    @Test
    void spiDiscoveryExposesParakeetRegistrar() {
        ServiceProvider<ModelRegistrar> provider = ServiceProvider.of(ModelRegistrar.class);
        assertTrue(provider.getExtensions().contains("PARAKEET"),
                "SPI 必须暴露 PARAKEET 扩展名，实际 " + provider.getExtensions());

        ModelRegistrar registrar = provider.getExtension("parakeet");
        assertNotNull(registrar, "按扩展名 parakeet 必须能取到实现");
        assertEquals(CliAsrModelRegistrar.class, registrar.getClass());

        // 静态初始化已注册；门户显式再调一次必须幂等，不改变目录内容
        int before = ModelRegistry.getAll().size();
        registrar.register(new ModelRegistry());
        assertEquals(before, ModelRegistry.getAll().size(), "重复注册必须幂等");
    }

    @Test
    void registersParakeetAsMetadataOnlyExternalCliModel() {
        ServiceProvider.of(ModelRegistrar.class).getExtension("parakeet").register(new ModelRegistry());

        ModelRegistry.Entry entry = ModelRegistry.get("parakeet-v3");
        assertNotNull(entry, "parakeet-v3 必须注册到模型目录");
        assertEquals("parakeet-v3", entry.modelId());
        // 翻译器由外部 CLI（CliAsrAudioClient）提供，注册表只登记可下载的模型元数据
        assertNull(entry.translatorClassName(), "CLI ASR 只登记元数据，不应绑定进程内翻译器");
        assertEquals(byte[].class, entry.inputType(), "音频输入按字节数组登记");
        assertEquals(String.class, entry.outputType(), "识别结果按文本输出");
        assertEquals(VirtualClient.class, entry.capabilityInterface(), "能力接口必须是 ASR 的 VirtualClient");
        assertNull(entry.relativePath(), "外部 CLI 模型不占本地相对路径");
        assertNotNull(entry.downloadUrl(), "必须登记模型下载地址");
        assertTrue(entry.downloadUrl().contains("parakeet-tdt-0.6b-v3"),
                "下载地址必须指向 Parakeet 模型，实际 " + entry.downloadUrl());
    }
}
