package com.chua.openai.support.portal;

import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EmbeddingClient} 门户真跑测试（落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表（仅 openai-starter 的 5 个兼容别名）、
 * 带参取用形态、未知 provider 显式不可用、空批次边界、远端不可达必抛异常，
 * 以及经本地 HttpServer 桩的真实 HTTP 链路（embeddings 向量解析：维度/逐分量保真）。</p>
 *
 * <p><b>未实测</b>：真实远端嵌入（需要有效凭据与外网）、本地 ONNX/PyTorch 引擎。</p>
 */
class EmbeddingClientPortalTest {

    /** 桩返回的固定 embeddings 响应（3 维向量）。 */
    private static final String RESPONSE = """
            {
              "object": "list",
              "data": [{"object": "embedding", "index": 0, "embedding": [0.1, 0.2, 0.3]}],
              "model": "text-embedding-3-small",
              "usage": {"prompt_tokens": 5, "total_tokens": 5}
            }
            """;

    /**
     * 门户必须注册的 provider 名（openai-starter 的实现族；common 的 memory 与
     * 本地引擎不在本模块 classpath 上，不在此断言）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "GITEE", "GITHUB", "OPENAI", "SENSETIME", "SILICONFLOW");

    /**
     * 注册表完整包含本模块 5 个别名、名称非空、实现类映射齐全
     * （common 自带 memory 实现，注册表总数大于别名数属预期）。
     */
    @Test
    void spiCatalogRegistersEveryEmbeddingProvider() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);
        Set<String> names = provider.getExtensions();
        Set<String> missing = new java.util.HashSet<>(EXPECTED);
        missing.removeAll(names);
        assertTrue(missing.isEmpty(), "缺少注册名: " + missing + "，实际: " + names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
    }

    /**
     * 本模块实现都依赖 {@code EmbeddingClientSetting}：{@code getExtension} 恒为 null 是设计，
     * 正确入口是 {@code getNewExtension(name, setting)}；common 的 memory 无参实现
     * 只须断言「至少一种形态可取」。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);
        for (String name : provider.getExtensions()) {
            if (EXPECTED.contains(name)) {
                assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            }
            EmbeddingClient client = provider.getNewExtension(name,
                    com.chua.common.support.ai.embedding.EmbeddingClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null，不得给出会返回假向量的客户端。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__",
                com.chua.common.support.ai.embedding.EmbeddingClientSetting.builder()
                        .provider("__no_such_provider__").appKey("k").build()));
        assertNull(EmbeddingClient.create("__no_such_provider__", "k"));
    }

    /**
     * 空输入属于显式边界：空数组/空白文本不得抛出 NPE，也不得凭空发起远端请求。
     */
    @Test
    void emptyInputBoundariesDoNotThrowOrFabricate() {
        EmbeddingClient openai = EmbeddingClient.create("openai", "k");
        assertNotNull(openai);
        assertEquals(0, openai.embeddingBatch(new String[0]).length, "空批次必须返回空数组");
        assertEquals(0, openai.embeddingBatch(null).length, "null 批次必须返回空数组");
        float[] blank = openai.embedding("   ");
        assertEquals(1536, blank.length, "空白文本走默认维度的零向量（既有设计），不发起请求");
    }

    /**
     * 远端不可达必须抛异常，绝不能静默返回空向量。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        EmbeddingClient openai = EmbeddingClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(openai);
        assertThrows(RuntimeException.class, () -> openai.embeddingBatch(new String[]{"hello"}));
    }

    /**
     * 真实 HTTP 链路：本地桩断言路径/请求体/认证头，向量必须保真解析为业务结论。
     */
    @Test
    void embeddingOverStubServerPreservesVectorComponents() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .on("/v1/embeddings", RESPONSE)) {
            String baseUrl = stub.start();
            EmbeddingClient client = EmbeddingClient.create(
                    com.chua.common.support.ai.embedding.EmbeddingClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            float[] vector = client.embedding("特征提取");
            assertEquals("/v1/embeddings", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("\"input\""), "请求体必须含 input: " + stub.allBodies());
            assertEquals(3, vector.length, "向量维度必须按响应保真");
            assertEquals(0.1f, vector[0], 1e-6f, "向量第 0 分量");
            assertEquals(0.2f, vector[1], 1e-6f, "向量第 1 分量");
            assertEquals(0.3f, vector[2], 1e-6f, "向量第 2 分量");
        }
    }
}
