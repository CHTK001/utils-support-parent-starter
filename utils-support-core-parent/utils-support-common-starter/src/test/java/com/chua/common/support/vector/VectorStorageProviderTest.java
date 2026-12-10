package com.chua.common.support.vector;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VectorStorageProvider} / {@link VectorStorage} 门户测试：内存实现的真实向量检索。
 *
 * <p>门户口径：调用方只经 {@code VectorStorageProvider.create(name, dimension, algorithm)}
 * 或 {@code providers()} 取实现、用 {@code add / search / size / remove / clear} 使用；
 * 断言落在「写进去的向量能被最近邻检索按相似度排序返回」。</p>
 *
 * <p>只覆盖 {@code memory} 实现（common-starter 内，纯内存可自证）；
 * milvus / mysql / postgresql / jvector / zvec 需要真实存储或原生库，只断言注册表。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class VectorStorageProviderTest {

    /**
     * 构造一条沿第 axis 维的单位向量，便于用余弦/内积区分远近。
     *
     * @param dimension 维度
     * @param axis      非零维
     * @return 向量
     */
    private static float[] unit(int dimension, int axis) {
        float[] data = new float[dimension];
        data[axis] = 1.0f;
        return data;
    }

    /**
     * 注册表：memory 实现必须登记，providers() 与 descriptors() 口径一致。
     */
    @Test
    void registryExposesMemoryProvider() {
        List<String> providers = VectorStorageProvider.providers();
        assertNotNull(providers, "providers() 不得为 null");
        assertFalse(providers.isEmpty(), "至少必须登记一个向量存储实现");
        assertTrue(providers.stream().anyMatch(p -> "memory".equalsIgnoreCase(p)),
                "memory 实现必须登记，实际 " + providers);

        List<VectorStorageDescriptor> descriptors = VectorStorageProvider.descriptors();
        assertNotNull(descriptors, "descriptors() 不得为 null");
        assertFalse(descriptors.isEmpty(), "descriptors() 不得为空");

        // 未知实现必须显式报错，不得返回 null
        assertThrows(IllegalArgumentException.class,
                () -> VectorStorageProvider.create("no-such-vector-store", 4,
                        VectorCompareAlgorithm.cosine()),
                "未知向量存储实现必须显式报错");
    }

    /**
     * 维度契约：创建时指定的维度必须如实回传，且不同维度不得混用。
     */
    @Test
    void dimensionIsHonoured() {
        try (VectorStorage storage = VectorStorageProvider.create("memory", 8,
                VectorCompareAlgorithm.cosine())) {
            assertNotNull(storage, "必须拿到存储实例");
            assertEquals(8, storage.dimension(), "dimension() 必须回传创建时指定的维度");
            assertEquals(0, storage.size(), "新建存储必须为空");
        }
    }

    /**
     * 最近邻检索：3 条正交向量，用其中一条查询，top-1 必须是它自己。
     */
    @Test
    void searchReturnsNearestNeighbourFirst() {
        try (VectorStorage storage = VectorStorageProvider.create("memory", 4,
                VectorCompareAlgorithm.cosine())) {
            float[] x = unit(4, 0);
            float[] y = unit(4, 1);
            float[] z = unit(4, 2);
            assertTrue(storage.add("x", x), "add 必须成功");
            assertTrue(storage.add("y", y), "add 必须成功");
            assertTrue(storage.add("z", z), "add 必须成功");
            assertEquals(3, storage.size(), "三条向量都应写入");

            List<Vector> hits = storage.search(x, 3);
            assertNotNull(hits, "search 不得返回 null");
            assertFalse(hits.isEmpty(), "search 必须返回命中");
            assertEquals("x", hits.get(0).id(),
                    "查询向量自身的相似度最高，必须排第一，实际 " + ids(hits));
            assertEquals(3, hits.size(), "topK=3 时应返回全部三条");

            List<Vector> topOne = storage.search(x, 1);
            assertEquals(1, topOne.size(), "topK=1 只能返回一条");
            assertEquals("x", topOne.get(0).id());
        }
    }

    /**
     * 生命周期：删除后检索不得再命中，clear 后 size 归零。
     */
    @Test
    void removeAndClearAffectSearch() {
        try (VectorStorage storage = VectorStorageProvider.create("memory", 4,
                VectorCompareAlgorithm.cosine())) {
            float[] a = unit(4, 0);
            float[] b = unit(4, 1);
            storage.add("a", a);
            storage.add("b", b);

            assertTrue(storage.remove("a"), "删除已存在的 id 必须返回 true");
            assertEquals(1, storage.size(), "删除后剩余一条");
            assertFalse(storage.search(a, 2).stream().anyMatch(v -> "a".equals(v.id())),
                    "已删除的向量不得再被检索到");

            storage.clear();
            assertEquals(0, storage.size(), "clear 后必须为空");
            assertTrue(storage.search(b, 2).isEmpty(), "clear 后检索不得命中任何向量");
        }
    }

    /**
     * 边界：查询维度与存储维度不一致时必须显式失败，不得静默返回错误结果。
     */
    @Test
    void mismatchedQueryDimensionFailsExplicitly() {
        try (VectorStorage storage = VectorStorageProvider.create("memory", 4,
                VectorCompareAlgorithm.cosine())) {
            storage.add("x", unit(4, 0));
            float[] wrong = new float[]{1.0f, 0.0f};
            assertThrows(Throwable.class, () -> storage.search(wrong, 1),
                    "维度不一致必须显式失败，不得返回错误排序结果");
        }
    }

    /**
     * 检索结果 id 串（失败信息用）。
     *
     * @param hits 命中
     * @return id 串
     */
    private static String ids(List<Vector> hits) {
        StringBuilder sb = new StringBuilder("[");
        for (Vector v : hits) {
            sb.append(v.id()).append(' ');
        }
        return sb.append(']').toString();
    }
}
