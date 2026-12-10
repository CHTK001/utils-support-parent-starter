package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.audio.VirtualClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.DEAD_ENDPOINT;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertModelDeclarations;
import static com.chua.common.support.ai.portal.AiPortalTestSupport.audioSetting;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VirtualClient}（ASR）门户测试。
 *
 * <p>覆盖 OpenAI 兼容远端实现、ONNX 本地实现、sherpa JNI 实现、safetensors 实现与
 * 外部 CLI（parakeet / nemo）实现。</p>
 *
 * <p><b>未实测</b>：本地模型真实转写、sherpa JNI、外部 CLI 进程、真实远端转写
 * （需要已下载模型 / 可执行文件 / 有效凭据）。本测试只覆盖注册表、能力声明与失败路径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class VirtualClientPortalTest {

    /**
     * 运行时真实注册的 provider 名。
     */
    private static final Set<String> EXPECTED = Set.of(
            "GITEE", "GITHUB", "NEMO-SPEECH", "NEMO-SPEECH-ASR", "ONNX", "OPENAI", "OPENAI-ASR",
            "PARAFORMER", "PARAFORMER-ONNX", "PARAFORMER-ZH-SMALL", "PARAKEET", "PARAKEET-V3",
            "SAFETENSORS", "SENSE-VOICE", "SENSETIME", "SENSEVOICE", "SENSEVOICE-SMALL",
            "SHERPA", "SHERPA-ASR", "SHERPA-ONNX", "SHERPA-ONNX-PARAFORMER", "SILICONFLOW",
            "WHISPER", "WHISPER-ONNX", "WHISPER-TINY", "ZIPFORMER", "ZIPFORMER-EN",
            "ZIPFORMER-EN-OFFLINE", "ZIPFORMER-STREAMING", "ZIPFORMER-ZH", "ZIPFORMER-ZH-EN",
            "ZIPFORMER-ZH-STREAMING");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(VirtualClient.class, "OPENAI",
                "utils-support-openai-starter");
    }

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryAsrProvider() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(32, names.size(), "ASR provider 注册数: " + names);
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
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            VirtualClient client = provider.getNewExtension(name, audioSetting(name.toLowerCase()));
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__", audioSetting("__no_such_provider__")));
        assertNull(VirtualClient.create("__no_such_provider__", "k"));
    }

    /**
     * 能力声明必须结构良好；OpenAI ASR 必须声明 3 个模型。
     */
    @Test
    void capabilityDeclarationsAreWellFormed() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        for (String name : provider.getExtensions()) {
            VirtualClient client = provider.getNewExtension(name, audioSetting(name.toLowerCase()));
            if (client == null) {
                continue;
            }
            assertModelDeclarations(name, client.models(), client.listModels());
        }

        VirtualClient openai = provider.getNewExtension("openai", audioSetting("openai"));
        assertNotNull(openai);
        assertEquals(3, openai.listModels().size(), "OpenAI ASR 必须声明 3 个模型: " + openai.listModels());
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空转写冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        VirtualClient client = VirtualClient.create("openai", "k", DEAD_ENDPOINT);
        assertNotNull(client);
        client.audio(new byte[64]);
        assertThrows(RuntimeException.class, client::transcribe);
    }

    /**
     * 音频文件不存在属于显式输入错误：必须抛异常，不得静默返回空文本。
     */
    @Test
    void missingAudioFileFailsExplicitly() {
        VirtualClient client = VirtualClient.create("openai", "k");
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.transcribe(Paths.get("no-such-audio-file.wav")));
    }
}
