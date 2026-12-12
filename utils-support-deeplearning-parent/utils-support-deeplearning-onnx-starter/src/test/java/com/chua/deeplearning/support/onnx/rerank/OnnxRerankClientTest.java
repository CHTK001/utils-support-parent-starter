package com.chua.deeplearning.support.onnx.rerank;

import com.chua.common.support.ai.rerank.RerankClient;
import com.chua.common.support.ai.rerank.RerankResponse;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnnxRerankClient} 门户测试：SPI 注册与无模型显式失败口径。
 *
 * <p>门户入口 = {@link RerankClient#create(String, String)}（SPI 按名 bge/onnx 双别名）。
 * 真实重排需下载 bge-reranker 权重（本模块测试类路径无权重资源），
 * 未注册模型时实现必须显式抛 {@link IllegalStateException} 点明模型未注册，
 * 不得静默返回空重排冒充成功。断言落在业务结论上：注册表、双别名同一实现、
 * 无模型调用显式失败、空候选的响应组装口径（接口默认方法）。</p>
 */
class OnnxRerankClientTest {

    @Test
    void bgeAndOnnxAliasesAreRegistered() {
        Set<String> names = ServiceProvider.of(RerankClient.class).getExtensions();
        assertTrue(names.contains("BGE"), "注册表必须含 BGE，实际 " + names);
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        RerankClient byBge = RerankClient.create("bge", "bge-reranker-v2-m3");
        RerankClient byOnnx = RerankClient.create("onnx", "bge-reranker-v2-m3");
        assertNotNull(byBge);
        assertNotNull(byOnnx);
        assertEquals(OnnxRerankClient.class, byBge.getClass());
        assertEquals(byBge.getClass(), byOnnx.getClass(), "bge/onnx 必须是同一实现类的双别名");
        assertNull(ServiceProvider.of(RerankClient.class).getExtension("no-such-rerank"),
                "未知实现必须返回 null");
        byBge.close();
        byOnnx.close();
    }

    @Test
    void unregisteredModelFailsExplicitly() {
        Assumptions.assumeTrue(
                ServiceProvider.of(RerankClient.class).getExtensions().contains("BGE"),
                "onnx-starter 未装配时本类跳过并标未实测");
        RerankClient client = RerankClient.create("bge", "bge-reranker-v2-m3");
        try {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> client.rerank("cats", List.of("cats sleep", "dogs bark")),
                    "无模型权重时必须显式失败，不得静默返回空重排");
            assertTrue(ex.getMessage() != null && !ex.getMessage().isBlank(),
                    "失败信息必须可读（点名未注册模型或原生库不可用），实际 " + ex.getMessage());
        } finally {
            client.close();
        }
    }

    @Test
    void responseRecordNormalizesNullResults() {
        RerankResponse response = new RerankResponse(null, 0, null);
        assertTrue(response.results().isEmpty(), "null 结果必须归一为空列表");
        assertEquals(0, response.total());
        assertThrows(IllegalArgumentException.class, () -> new RerankResponse(List.of(), -1, null),
                "负 total 必须在构造期拒绝");
    }
}
