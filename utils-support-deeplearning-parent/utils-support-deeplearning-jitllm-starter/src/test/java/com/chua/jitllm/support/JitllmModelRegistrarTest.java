package com.chua.jitllm.support;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelRegistrar;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.jitllm.support.gguf.GgufEmbeddingModelRegistrar;
import com.chua.jitllm.support.gguf.GgufModelRegistrar;
import com.chua.jitllm.support.llama3.GpuLlama3ModelRegistrar;
import com.chua.jitllm.support.llama3.LlamaServerModelRegistrar;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelRegistrar} 门户测试：jitllm（GGUF / llama.cpp）模型注册器。
 *
 * <p>四个实现分别登记 GPU 侧、sidecar 侧、聊天 GGUF 与嵌入 GGUF 目录。测试经门户
 * {@link ServiceProvider} 取实现并断言目录规模与关键元数据，不触碰内部 {@code registerAll}。</p>
 */
class JitllmModelRegistrarTest {

    private static final String T_LLAMA3 = "com.chua.jitllm.support.llama3.translator.Llama3ChatTranslator";
    private static final String T_LLAMA_SERVER = "com.chua.jitllm.support.llama3.translator.LlamaServerChatTranslator";
    private static final String T_EMBEDDING = "com.chua.jitllm.support.embedding.JitllmEmbeddingTranslator";

    private static ServiceProvider<ModelRegistrar> provider() {
        return ServiceProvider.of(ModelRegistrar.class);
    }

    @Test
    void spiDiscoveryExposesAllFourRegistrars() {
        ServiceProvider<ModelRegistrar> provider = provider();
        assertTrue(provider.getExtensions().containsAll(
                        List.of("GPULLAMA3", "LLAMASERVER", "GGUF", "GGUFEMBEDDING")),
                "SPI 必须同时暴露四个 jitllm 实现，实际 " + provider.getExtensions());

        assertEquals(GpuLlama3ModelRegistrar.class, provider.getExtension("gpullama3").getClass());
        assertEquals(LlamaServerModelRegistrar.class, provider.getExtension("llamaserver").getClass());
        assertEquals(GgufModelRegistrar.class, provider.getExtension("gguf").getClass());
        assertEquals(GgufEmbeddingModelRegistrar.class, provider.getExtension("ggufembedding").getClass());
    }

    @Test
    void gpuRegistrarRegistersFourChatModels() {
        ServiceProvider<ModelRegistrar> provider = provider();
        provider.getExtension("gpullama3").register(new ModelRegistry());

        for (String id : List.of("llama-3-8b-it", "llama-3-70b-it", "llama-3-2b-it", "minicpm5-2b-it")) {
            assertNotNull(ModelRegistry.get(id), "GPU Llama3 必须登记模型 " + id);
        }

        ModelRegistry.Entry entry = ModelRegistry.get("llama-3-8b-it");
        assertEquals(T_LLAMA3, entry.translatorClassName());
        assertEquals(String.class, entry.inputType());
        assertEquals(String.class, entry.outputType());
        assertEquals(Object.class, entry.capabilityInterface(),
                "GPU 侧只登记模型，不锁定具体能力接口");
        assertEquals("../llama3/Meta-Llama-3-8B-Instruct.Q4_K_M.gguf", entry.relativePath());
    }

    @Test
    void serverRegistrarRegistersSidecarModel() {
        provider().getExtension("llamaserver").register(new ModelRegistry());

        ModelRegistry.Entry entry = ModelRegistry.get("lfm3-1.7b");
        assertNotNull(entry, "sidecar 模型 lfm3-1.7b 必须登记");
        assertEquals(T_LLAMA_SERVER, entry.translatorClassName());
        assertEquals(Object.class, entry.capabilityInterface());
        assertEquals("../llama3/LFM3-1.7B-Q4_K_M.gguf", entry.relativePath());
    }

    @Test
    void ggufRegistrarRegistersChatCatalogWithHardwareHints() {
        provider().getExtension("gguf").register(new ModelRegistry());

        long chatModels = ModelRegistry.getAll().stream()
                .filter(e -> e.capabilityInterface() == ChatClient.class)
                .count();
        assertEquals(24, chatModels, "GGUF 聊天目录应为 24 个模型");

        ModelRegistry.Entry entry = ModelRegistry.get("llama-3.2-1b-it");
        assertNotNull(entry);
        assertEquals(T_LLAMA3, entry.translatorClassName());
        assertEquals(String.class, entry.inputType());
        assertEquals(String.class, entry.outputType());
        assertEquals(ChatClient.class, entry.capabilityInterface());
        assertEquals("../llama3/Llama-3.2-1B-Instruct-Q4_K_M.gguf", entry.relativePath());
        assertNotNull(entry.hardwareConfig(), "GGUF 模型必须带显存/推荐度提示");
        assertTrue(entry.hardwareConfig().minVramMb() > 0, "最少显存必须为正数");

        assertNotNull(ModelRegistry.get("llama-3.3-70b-it"));
        assertNotNull(ModelRegistry.get("qwen3-8b"));
        assertNotNull(ModelRegistry.get("phi-4"));
    }

    @Test
    void embeddingRegistrarRegistersThreeEmbeddingModels() {
        provider().getExtension("ggufembedding").register(new ModelRegistry());

        long embeddingModels = ModelRegistry.getAll().stream()
                .filter(e -> e.capabilityInterface() == EmbeddingClient.class)
                .count();
        assertEquals(3, embeddingModels, "GGUF 嵌入目录应为 3 个模型");

        ModelRegistry.Entry entry = ModelRegistry.get("bge-m3");
        assertNotNull(entry);
        assertEquals(T_EMBEDDING, entry.translatorClassName());
        assertEquals(String.class, entry.inputType());
        assertEquals(float[].class, entry.outputType(), "嵌入输出必须是 float[]");
        assertEquals(EmbeddingClient.class, entry.capabilityInterface());
        assertNotNull(entry.hardwareConfig());

        assertNotNull(ModelRegistry.get("bge-small-zh-v1.5"));
        assertNotNull(ModelRegistry.get("nomic-embed-text-v1.5"));
        // 嵌入模型不登记到聊天能力下，避免被调度成对话模型
        assertFalse(ModelRegistry.getAll().stream()
                        .anyMatch(e -> e.capabilityInterface() == ChatClient.class
                                && e.modelId().startsWith("bge-")),
                "嵌入模型不得混入 ChatClient 能力目录");
    }
}
