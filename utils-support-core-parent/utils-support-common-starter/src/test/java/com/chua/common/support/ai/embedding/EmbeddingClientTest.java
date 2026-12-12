package com.chua.common.support.ai.embedding;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EmbeddingClient} 门户测试：本地 {@code memory} 实现真实向量语义。
 *
 * <p>门户入口 = {@link EmbeddingClient#create(String, String)}（SPI 按名取实现）；
 * 本模块只注册 {@code memory}（哈希伪向量、L2 归一化），其余 provider
 * （openai 等）不在本模块类路径上，未知 provider 必须返回 null。
 * 断言落在业务结论：同文本同向量、不同文本不同向量、范数为 1、维度可配、
 * 批量顺序与逐条一致、响应包装的索引/维度正确。</p>
 */
class EmbeddingClientTest {

    private static double norm(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += (double) v * v;
        }
        return Math.sqrt(sum);
    }

    @Test
    void memoryProviderIsRegisteredAndUnknownReturnsNull() {
        Set<String> names = ServiceProvider.of(EmbeddingClient.class).getExtensions();
        assertTrue(names.contains("MEMORY"), "SPI 注册表必须包含 MEMORY，实际 " + names);
        EmbeddingClient client = EmbeddingClient.create("memory", "ignored-key");
        assertNotNull(client, "memory 实现必须可创建");
        assertEquals(MemoryEmbeddingClient.class, client.getClass());
        assertNull(EmbeddingClient.create("no-such-provider-xyz", "k"),
                "未知 provider（本模块未装配 openai 等实现）必须返回 null");
    }

    @Test
    void sameTextSameVectorDifferentTextDifferentVector() {
        EmbeddingClient client = EmbeddingClient.create("memory", null);
        float[] first = client.embedding("hello world");
        float[] again = client.embedding("hello world");
        assertEquals(1536, first.length, "默认维度必须是 1536");
        assertArrayEquals(first, again, "同文本必须得到逐位相同的向量（确定性）");
        assertNotEquals(0, Arrays.compare(first, client.embedding("different text")),
                "不同文本必须得到不同向量");
    }

    @Test
    void vectorsAreUnitNormIncludingNullAndEmptyText() {
        EmbeddingClient client = EmbeddingClient.create("memory", null);
        assertEquals(1.0, norm(client.embedding("some text")), 1e-5, "向量必须 L2 归一化为范数 1");
        // null/空文本在实现里按合法输入（hash=0 路径），不得抛错且仍归一化
        assertEquals(1536, client.embedding(null).length);
        assertEquals(1.0, norm(client.embedding(null)), 1e-5);
        assertEquals(1.0, norm(client.embedding("")), 1e-5);
    }

    @Test
    void dimensionsChainChangesOutputLength() {
        EmbeddingClient client = EmbeddingClient.create("memory", null);
        assertEquals(8, client.dimensions(8).embedding("x").length, "dimensions(8) 必须改输出维度");
        assertEquals(1.0, norm(client.dimensions(8).embedding("x")), 1e-5, "改维度后仍须归一化");
    }

    @Test
    void batchMatchesSinglesInOrder() {
        EmbeddingClient client = EmbeddingClient.create("memory", null);
        float[][] batch = client.embeddingBatch(new String[]{"t1", "t2", "t3"});
        assertEquals(3, batch.length);
        assertArrayEquals(client.embedding("t1"), batch[0], "批量[0] 必须等于单条 t1");
        assertArrayEquals(client.embedding("t2"), batch[1], "批量[1] 必须等于单条 t2");
        assertArrayEquals(client.embedding("t3"), batch[2], "批量[2] 必须等于单条 t3");
        assertEquals(0, client.embeddingBatch(new String[0]).length, "空数组批量必须返回空数组");
    }

    @Test
    void responseWrappersCarryIndexAndDimensions() {
        EmbeddingClient client = EmbeddingClient.create("memory", null);
        EmbeddingResponse single = client.embeddingWithResponse("one");
        assertEquals(1, single.embeddings().size());
        assertEquals(0, single.embeddings().get(0).index());
        assertEquals(1536, single.embeddings().get(0).dimensions());
        assertEquals(1536, single.embeddings().get(0).vector().length);

        EmbeddingResponse batch = client.embeddingBatchWithResponse(new String[]{"a", "b"});
        assertEquals(2, batch.embeddings().size());
        assertEquals(0, batch.embeddings().get(0).index());
        assertEquals(1, batch.embeddings().get(1).index());
        assertArrayEquals(client.embedding("b"), batch.embeddings().get(1).vector(),
                "批量响应顺序必须与输入一致");
    }

    @Test
    void asyncMatchesSyncAndModelsDefaultEmpty() throws Exception {
        EmbeddingClient client = EmbeddingClient.create("memory", null);
        float[] async = client.embeddingAsync("async-text").get(5, TimeUnit.SECONDS);
        assertArrayEquals(client.embedding("async-text"), async, "异步结果必须与同步一致");
        // 本地实现不声明模型目录（默认实现返回空）
        assertTrue(client.models().isEmpty(), "memory 实现 models() 必须为空");
        assertTrue(client.listModels().isEmpty(), "listModels() 必须为空");
    }
}
