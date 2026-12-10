package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.chat.AuthHeaders;
import com.chua.common.support.ai.translate.TranslateClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.DEAD_ENDPOINT;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.translateSetting;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TranslateClient} 门户测试。
 *
 * <p>翻译门户的所有实现都依赖 {@link com.chua.common.support.ai.translate.TranslateClientSetting}，
 * 因此统一走 {@code getNewExtension(name, setting)}；这同时验证了「无参 getExtension 恒 null」
 * 是设计而非缺陷。</p>
 *
 * <p><b>未实测</b>：真实翻译结果（需要有效凭据与外网），本测试只覆盖离线契约。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TranslateClientPortalTest {

    /**
     * 运行时真实注册的 provider 名（openai 兼容族 + bilibili）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "BILIBILI", "CUSTOM", "DOTS", "GITEE", "GITHUB",
            "INDEX-TRANSLATE", "OPENAI", "SENSETIME", "SILICONFLOW");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(TranslateClient.class, "OPENAI",
                "utils-support-openai-starter");
    }

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryTranslateProvider() {
        ServiceProvider<TranslateClient> provider = ServiceProvider.of(TranslateClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(9, names.size(), "翻译 provider 注册数: " + names);
        assertContainsAll(EXPECTED, names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
    }

    /**
     * 形态②：全部实现需要构造参数，{@code getExtension} 恒 null，{@code getNewExtension} 可取。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        ServiceProvider<TranslateClient> provider = ServiceProvider.of(TranslateClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            TranslateClient client = provider.getNewExtension(name, translateSetting(name.toLowerCase()));
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<TranslateClient> provider = ServiceProvider.of(TranslateClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__", translateSetting("__no_such_provider__")));
        assertNull(TranslateClient.create("__no_such_provider__", "k"));
    }

    /**
     * 认证头：无 key 返回 null；有 key 时标准 Bearer；authScheme=none 显式不发头。
     */
    @Test
    void authHeaderFollowsKeyAndScheme() {
        assertNull(TranslateClient.create("openai", "").resolveAuthHeader(), "无 key 不得发送认证头");

        Map.Entry<String, String> auth = TranslateClient.create("openai", "sk-test").resolveAuthHeader();
        assertNotNull(auth, "有 key 必须有认证头");
        assertEquals(AuthHeaders.DEFAULT_HEADER, auth.getKey());
        assertEquals("Bearer sk-test", auth.getValue());

        TranslateClient none = TranslateClient.create(
                com.chua.common.support.ai.translate.TranslateClientSetting.builder()
                        .provider("openai").appKey("sk-test").authScheme("none").build());
        assertNull(none.resolveAuthHeader(), "authScheme=none 必须显式不发认证头");
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空译文冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        TranslateClient client = TranslateClient.create("openai", "k", DEAD_ENDPOINT);
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.translateSync("hello"));
    }
}
