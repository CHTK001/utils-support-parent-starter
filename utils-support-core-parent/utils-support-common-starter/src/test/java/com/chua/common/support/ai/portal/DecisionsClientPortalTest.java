package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.chat.DecisionQuestion;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.chat.DecisionsRequest;
import com.chua.common.support.ai.chat.DecisionsSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.DEAD_ENDPOINT;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.decisionsSetting;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DecisionsClient} 门户测试。
 *
 * <p>只经门户入口验证：SPI 注册表完整性、带参构造的取用形态、未知 provider 的显式不可用、
 * 请求边界的显式拒绝，以及「远端不可达必须抛异常而不是返回假决策」。</p>
 *
 * <p><b>未实测</b>：真实 OpenAI / SystemOne 上游的成功决策（需要有效凭据与外网），
 * 本测试只覆盖离线可断言的契约。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DecisionsClientPortalTest {

    /**
     * 门户必须注册的 provider 名（运行时装配 openai-starter 后的真实注册表）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "CUSTOM", "DECISIONS", "DOTS", "GITEE", "GITHUB", "JEV", "KILO",
            "OPENAI", "SENSETIME", "SILICONFLOW", "SYSTEM-ONE", "SYSTEMONE", "TYPESAFE");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(DecisionsClient.class, "OPENAI",
                "utils-support-openai-starter");
    }

    /**
     * 注册表必须完整、名称非空，且每个名字都映射到实现类。
     */
    @Test
    void spiCatalogRegistersEveryDecisionProvider() {
        ServiceProvider<DecisionsClient> provider = ServiceProvider.of(DecisionsClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(13, names.size(), "决策 provider 注册数: " + names);
        assertContainsAll(EXPECTED, names);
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
        ServiceProvider<DecisionsClient> provider = ServiceProvider.of(DecisionsClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            DecisionsClient client = provider.getNewExtension(name, decisionsSetting(name.toLowerCase()));
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
            assertNotNull(client.getSetting(), "实例必须携带配置: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null（由调用方报错），不得给出哑客户端。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<DecisionsClient> provider = ServiceProvider.of(DecisionsClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__", decisionsSetting("__no_such_provider__")));
        DecisionsSetting noBaseUrl = DecisionsSetting.builder()
                .provider("__no_such_provider__").appKey("k").build();
        assertNull(DecisionsClient.create(noBaseUrl), "没给 baseUrl 时不得回落任何实现");
    }

    /**
     * 设计内的兜底：给了 baseUrl 才按 OpenAI 兼容协议回落，且兜底目标是真实实现类。
     */
    @Test
    void unknownProviderFallsBackToOpenAiOnlyWhenBaseUrlGiven() {
        DecisionsClient client = DecisionsClient.create("__no_such_provider__", "k", DEAD_ENDPOINT);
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
                () -> client.decide((DecisionsRequest) null));
        assertNotNull(error.getMessage());
    }

    /**
     * 空白 input / 空 questions 必须显式 IllegalArgumentException。
     */
    @Test
    void blankInputAndEmptyQuestionsAreRejected() {
        DecisionsClient client = DecisionsClient.create("openai", "k");
        assertThrows(IllegalArgumentException.class, () -> client.decide(
                DecisionsRequest.create("   ", List.of(DecisionQuestion.noul("q", "是否为垃圾内容")))));
        assertThrows(IllegalArgumentException.class, () -> client.decide(
                DecisionsRequest.create("证据", List.of())));
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空决策 / 假决策。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        DecisionsClient client = DecisionsClient.create("openai", "k", DEAD_ENDPOINT);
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
}
