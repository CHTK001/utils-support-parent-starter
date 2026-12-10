package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.audio.TextToAudioClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.DEAD_ENDPOINT;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertModelDeclarations;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.textToAudioSetting;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TextToAudioClient}（TTS）门户测试。
 *
 * <p>覆盖 OpenAI 兼容远端实现与本地 ONNX / sherpa / safetensors / mosi 实现。</p>
 *
 * <p><b>未实测</b>：本地模型真实合成音频、sherpa JNI 合成（需要已下载模型 / 原生库），
 * 以及真实远端合成（需要有效凭据）。本测试只覆盖注册表、能力声明与不可用失败路径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TextToAudioClientPortalTest {

    /**
     * 运行时真实注册的 provider 名。
     *
     * <p>注意 {@code MMS-TTS} 只在实现类的 {@code @Spi} 注解里声明（索引文件没有该行），
     * 框架会把注解名并入注册表，因此运行时是 19 个而非索引文件的 18 行。</p>
     */
    private static final Set<String> EXPECTED = Set.of(
            "GITEE", "GITHUB", "MMS-TTS", "MOSI", "MOSS", "MOSS-TTS", "MOSS-TTS-NANO",
            "ONNX", "OPENAI", "OPENAI-TTS", "POCKET-TTS", "SAFETENSORS", "SENSETIME",
            "SHERPA", "SHERPA-ONNX", "SHERPA-TTS", "SILICONFLOW", "VITS", "VITS-ICEFALL-ZH");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(TextToAudioClient.class, "OPENAI",
                "utils-support-openai-starter");
    }

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryTextToAudioProvider() {
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(19, names.size(), "TTS provider 注册数: " + names);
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
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            TextToAudioClient client = provider.getNewExtension(name, textToAudioSetting(name.toLowerCase()));
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__", textToAudioSetting("__no_such_provider__")));
        assertNull(TextToAudioClient.create("__no_such_provider__", "k"));
    }

    /**
     * 能力声明必须结构良好；声明了模型的实现不得出现空白 id。
     */
    @Test
    void capabilityDeclarationsAreWellFormed() {
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        for (String name : provider.getExtensions()) {
            TextToAudioClient client = provider.getNewExtension(name, textToAudioSetting(name.toLowerCase()));
            if (client == null) {
                continue;
            }
            assertModelDeclarations(name, client.models(), client.listModels());
        }

        TextToAudioClient openai = provider.getNewExtension("openai", textToAudioSetting("openai"));
        assertNotNull(openai);
        assertEquals(3, openai.listModels().size(), "OpenAI TTS 必须声明 3 个模型: " + openai.listModels());
        assertTrue(openai.listModels().contains("tts-1"));
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空音频冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        TextToAudioClient client = TextToAudioClient.create("openai", "k", DEAD_ENDPOINT);
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.synthesize("hello"));
    }
}
