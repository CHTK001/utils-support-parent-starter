package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.DEAD_ENDPOINT;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertModelDeclarations;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.embeddingSetting;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EmbeddingClient} 门户测试。
 *
 * <p>覆盖两种取用形态：{@code memory} 有无参构造走 {@code getExtension}；
 * 其余需带 {@code EmbeddingClientSetting} 的实现走 {@code getNewExtension(name, setting)}。</p>
 *
 * <p><b>未实测</b>：真实远端嵌入与本地模型推理结果（需要有效凭据 / 已下载权重），
 * 本测试只覆盖离线可断言的注册表、能力声明、内存实现行为与不可用失败路径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class EmbeddingClientPortalTest {

    /**
     * 运行时真实注册的 provider 名（common 的 memory + openai 兼容族 + 本地引擎）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "GITEE", "GITHUB", "JITLLM", "MEMORY", "ONNX",
            "OPENAI", "PYTORCH", "SAFETENSORS", "SENSETIME", "SILICONFLOW");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(EmbeddingClient.class, "OPENAI",
                "utils-support-openai-starter");
    }

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryEmbeddingProvider() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(10, names.size(), "嵌入 provider 注册数: " + names);
        assertContainsAll(EXPECTED, names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
    }

    /**
     * 两种取用形态必须同时成立：
     * <ul>
     *   <li>{@code MEMORY} 有无参构造，{@code getExtension} 可取；</li>
     *   <li>{@code OPENAI} 只有带参构造，{@code getExtension} 为 null，{@code getNewExtension} 可取。</li>
     * </ul>
     * 其余名字至少有一种形态可取。
     */
    @Test
    void bothSpiResolutionShapesWork() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);

        assertNotNull(provider.getExtension("memory"), "无参实现必须能通过 getExtension 取到");
        assertNull(provider.getExtension("openai"), "带参实现用 getExtension 必须为 null（设计）");
        assertNotNull(provider.getNewExtension("openai", embeddingSetting("openai")),
                "带参实现必须能通过 getNewExtension 取到");

        for (String name : provider.getExtensions()) {
            EmbeddingClient direct = provider.getExtension(name);
            EmbeddingClient constructed = provider.getNewExtension(name, embeddingSetting(name.toLowerCase()));
            assertTrue(direct != null || constructed != null,
                    "注册项必须至少有一种可取形态: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null，不得给出会返回假向量的客户端。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__", embeddingSetting("__no_such_provider__")));
        assertNull(EmbeddingClient.create("__no_such_provider__", "k"));
    }

    /**
     * 内存实现的能力：确定性、维度可控、向量已归一化。
     */
    @Test
    void memoryProviderIsDeterministicAndNormalized() {
        EmbeddingClient memory = EmbeddingClient.create("memory", "");
        assertNotNull(memory);

        float[] first = memory.dimensions(8).embedding("特征提取");
        float[] second = memory.dimensions(8).embedding("特征提取");
        assertEquals(8, first.length, "维度必须按配置生效");
        assertArrayEquals(first, second, "同一文本必须得到相同向量（确定性）");

        double norm = 0;
        for (float value : first) {
            norm += (double) value * value;
        }
        assertEquals(1.0, Math.sqrt(norm), 1e-3, "向量必须归一化");
    }

    /**
     * 能力声明必须结构良好：不得返回 null；空白 id 不得出现在 listModels；
     * 本地引擎在场时必须声明模型。
     */
    @Test
    void capabilityDeclarationsAreWellFormed() {
        ServiceProvider<EmbeddingClient> provider = ServiceProvider.of(EmbeddingClient.class);
        for (String name : provider.getExtensions()) {
            EmbeddingClient client = provider.getNewExtension(name, embeddingSetting(name.toLowerCase()));
            if (client == null) {
                continue;
            }
            assertModelDeclarations(name, client.models(), client.listModels());
        }

        EmbeddingClient onnx = provider.getNewExtension("onnx", embeddingSetting("onnx"));
        if (onnx != null) {
            assertTrue(onnx.listModels().size() > 0, "onnx 本地嵌入必须声明模型清单");
        }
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
        EmbeddingClient openai = EmbeddingClient.create("openai", "k", DEAD_ENDPOINT);
        assertNotNull(openai);
        assertThrows(RuntimeException.class, () -> openai.embeddingBatch(new String[]{"hello"}));
    }
}
