package com.chua.openai.support.portal;

import com.chua.common.support.ai.chat.DecisionQuestion;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.chat.DecisionsResult;
import com.chua.common.support.ai.chat.DecisionsSetting;
import com.chua.common.support.ai.decision.DecisionType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DecisionsClient} 门户真跑测试（落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表、带参取用形态、未知 provider 显式不可用、
 * null 请求显式拒绝、远端不可达必抛异常，以及经本地 HttpServer 桩的真实
 * HTTP 链路（路径/请求体/认证头/三种答案与 usage 解析/真异步）。</p>
 *
 * <p><b>未实测</b>：真实 OpenAI 上游（需要有效凭据与外网）；SystemOne 协议真实上游。</p>
 */
class DecisionsClientPortalTest {

    /** 桩返回的固定 decisions 响应（predicate/choice/score 三类答案齐全）。 */
    private static final String RESPONSE = """
            {
              "model": "gpt-6-luna",
              "answers": [
                {"type": "predicate", "name": "hasDuplicatedCharge", "probability": 0.92},
                {"type": "choice", "name": "department", "choice": "billing", "confidence": 0.8,
                 "probabilities": [{"value": "billing", "probability": 0.8}, {"value": "technical", "probability": 0.2}]},
                {"type": "score", "name": "severity", "score": 3.0, "confidence": 0.7,
                 "probabilities": [{"label": "0", "value": 0, "probability": 0.1}, {"label": "3", "value": 3, "probability": 0.8}]}
              ],
              "usage": {"input_tokens": 42, "output_tokens": 17, "total_tokens": 59}
            }
            """;

    /**
     * 门户必须注册的 provider 名（运行时装配 openai-starter 后的真实注册表）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "CUSTOM", "DECISIONS", "DOTS", "GITEE", "GITHUB", "JEV", "KILO",
            "OPENAI", "SENSETIME", "SILICONFLOW", "SYSTEM-ONE", "SYSTEMONE", "TYPESAFE");

    private static DecisionsSetting setting(String baseUrl) {
        return DecisionsSetting.builder()
                .provider("openai")
                .baseUrl(baseUrl)
                .appKey("portal-test-key")
                .timeoutMillis(10_000L)
                .temperature(0.6)
                .maxTokens(512)
                .topP(0.9)
                .build();
    }

    /**
     * 注册表必须完整、名称非空，且每个名字都映射到实现类。
     */
    @Test
    void spiCatalogRegistersEveryDecisionProvider() {
        var provider = com.chua.common.support.spi.ServiceProvider.of(DecisionsClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(13, names.size(), "决策 provider 注册数: " + names);
        Set<String> missing = new java.util.HashSet<>(EXPECTED);
        missing.removeAll(names);
        assertTrue(missing.isEmpty(), "缺少注册名: " + missing + "，实际: " + names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
        assertEquals(13, provider.listType().size(), "listType 必须与 getExtensions 同口径");
    }

    /**
     * 形态②：决策实现都依赖 {@link DecisionsSetting}，{@code getExtension} 恒为 null 是设计，
     * 正确入口是 {@code getNewExtension(name, setting)}。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        var provider = com.chua.common.support.spi.ServiceProvider.of(DecisionsClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            DecisionsClient client = provider.getNewExtension(name, DecisionsSetting.builder()
                    .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
            assertNotNull(client.getSetting(), "实例必须携带配置: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null（由调用方报错），不得给出哑客户端。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        var provider = com.chua.common.support.spi.ServiceProvider.of(DecisionsClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__",
                DecisionsSetting.builder().provider("__no_such_provider__").appKey("k").build()));
        assertNull(DecisionsClient.create(DecisionsSetting.builder()
                .provider("__no_such_provider__").appKey("k").build()),
                "没给 baseUrl 时不得回落任何实现");
    }

    /**
     * 设计内的兜底：给了 baseUrl 才按 OpenAI 兼容协议回落，且兜底目标是真实实现类。
     */
    @Test
    void unknownProviderFallsBackToOpenAiOnlyWhenBaseUrlGiven() {
        DecisionsClient client = DecisionsClient.create("__no_such_provider__", "k", "http://127.0.0.1:1");
        assertNotNull(client, "给了 baseUrl 必须按 OpenAI 兼容协议兜底");
        assertEquals("com.chua.openai.support.OpenAiDecisionsClient", client.getClass().getName());
    }

    /**
     * null 请求必须显式 IllegalArgumentException，不得 NPE。
     */
    @Test
    void nullRequestIsRejected() {
        DecisionsClient client = DecisionsClient.create("openai", "k");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> client.decide((com.chua.common.support.ai.chat.DecisionsRequest) null));
        assertNotNull(error.getMessage());
    }

    /**
     * 空白 input / 空 questions 必须显式 IllegalArgumentException。
     */
    @Test
    void blankInputAndEmptyQuestionsAreRejected() {
        DecisionsClient client = DecisionsClient.create("openai", "k");
        assertThrows(IllegalArgumentException.class, () -> client.decide(
                com.chua.common.support.ai.chat.DecisionsRequest.create("   ",
                        List.of(DecisionQuestion.noul("q", "是否为垃圾内容")))));
        assertThrows(IllegalArgumentException.class, () -> client.decide(
                com.chua.common.support.ai.chat.DecisionsRequest.create("证据", List.of())));
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空决策 / 假决策。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        DecisionsClient client = DecisionsClient.create("openai", "k", "http://127.0.0.1:1");
        assertThrows(RuntimeException.class, () -> client.decide("这是一段文本",
                List.of(DecisionQuestion.choice("部门", "哪个部门处理?",
                        Map.of("billing", "账单退款", "technical", "产品问题")))));
    }

    /**
     * 认证头解析：无 key 时不得拼出 {@code Bearer null}。
     */
    @Test
    void blankKeyResolvesNoAuthHeader() {
        DecisionsClient client = DecisionsClient.create("openai", "");
        assertNull(client.resolveAuthHeader(), "无 key 必须不发送认证头");
    }

    /**
     * 真实 HTTP 链路：本地桩断言路径/请求体/认证头，三种答案与 usage 必须收敛为统一结论。
     */
    @Test
    void decideOverStubServerConvergesAllThreeAnswerShapes() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().on("/v1/decisions", RESPONSE)) {
            String baseUrl = stub.start();
            DecisionsResult result = DecisionsClient.create(setting(baseUrl))
                    .question(DecisionQuestion.noul("hasDuplicatedCharge", "是否重复扣费"))
                    .question(DecisionQuestion.choice("department", "哪个部门处理？",
                            Map.of("billing", "账单退款", "technical", "产品问题")))
                    .question(DecisionQuestion.score("severity", "严重程度", List.of("低", "中", "高", "严重")))
                    .decide("我被收取了两次款。", null);

            assertEquals("/v1/decisions", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("\"model\""), "请求体必须含 model: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("\"input\""), "请求体必须含 input: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("hasDuplicatedCharge"), "请求体必须含问题名: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("\"temperature\":0.6"), "temperature 必须透传: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("\"maxTokens\":512"), "maxTokens 必须透传: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("\"topP\":0.9"), "topP 必须透传: " + stub.allBodies());

            assertEquals("yes", result.answers().get("hasDuplicatedCharge").label(), "noul 标签由概率推导");
            assertEquals(0.92, result.answers().get("hasDuplicatedCharge").probability(), 1e-9, "noul 概率");
            assertEquals(DecisionType.NOUL, result.answers().get("hasDuplicatedCharge").type());
            assertEquals("billing", result.answers().get("department").choice(), "choice 选中值");
            assertEquals(0.2, result.answers().get("department").probabilityOf("technical"), 1e-9, "choice 分布");
            assertEquals(3.0, result.answers().get("severity").score(), 1e-9, "score 期望分");
            assertEquals("严重", result.answers().get("severity").levelOf(3), "score 标签表由问题定义补齐");
            assertEquals("gpt-6-luna", result.model(), "模型回读");
            assertEquals(42, result.usage().getInputTokens(), "usage 输入 tokens");
            assertEquals(59, result.usage().getTotalTokens(), "usage 总 tokens");
        }
    }

    /**
     * 真异步：{@code decideAsync} 必须经 SDK 异步服务下发（路径断言 + 结论断言）。
     */
    @Test
    void decideAsyncOverStubServerIsReallyAsync() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().on("/v1/decisions", RESPONSE)) {
            String baseUrl = stub.start();
            DecisionsClient client = DecisionsClient.create(setting(baseUrl));
            DecisionsResult result = client
                    .question(DecisionQuestion.noul("hasDuplicatedCharge", "是否重复扣费"))
                    .decideAsync("text", null).get();
            assertEquals("/v1/decisions", stub.firstPath());
            assertEquals("yes", result.answers().get("hasDuplicatedCharge").label(), "异步 noul 标签");
            assertEquals(0.92, result.answers().get("hasDuplicatedCharge").probability(), 1e-9, "异步 noul 概率");
        }
    }
}
