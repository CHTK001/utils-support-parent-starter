package com.chua.openai.support.portal;

import com.chua.common.support.ai.audio.VirtualClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VirtualClient}（ASR）门户真跑测试（落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表（仅 openai-starter 的 6 个兼容别名）、
 * 带参取用形态、未知 provider 显式不可用、能力声明非空无空白 id、
 * 文件不存在显式失败、远端不可达必抛异常，以及经本地 HttpServer 桩的真实
 * HTTP 链路（multipart 转写：路径/model/认证头与 text 收敛）。</p>
 *
 * <p><b>未实测</b>：真实远端转写（需要有效凭据与外网）；本地 ONNX/sherpa/CLI 实现
 * （不在本模块 classpath 上）。</p>
 */
class VirtualClientPortalTest {

    /**
     * 门户必须注册的 provider 名（openai-starter 的实现族）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "GITEE", "GITHUB", "OPENAI", "OPENAI-ASR", "SENSETIME", "SILICONFLOW");

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryAsrProvider() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(6, names.size(), "ASR provider 注册数: " + names);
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
     * 形态②：全部实现需要构造参数，{@code getExtension} 恒 null，{@code getNewExtension} 可取。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            VirtualClient client = provider.getNewExtension(name,
                    com.chua.common.support.ai.audio.AudioClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__",
                com.chua.common.support.ai.audio.AudioClientSetting.builder()
                        .provider("__no_such_provider__").appKey("k").build()));
        assertNull(VirtualClient.create("__no_such_provider__", "k"));
    }

    /**
     * 能力声明必须结构良好；OpenAI ASR 必须声明 3 个模型。
     */
    @Test
    void capabilityDeclarationsAreWellFormed() {
        ServiceProvider<VirtualClient> provider = ServiceProvider.of(VirtualClient.class);
        for (String name : provider.getExtensions()) {
            VirtualClient client = provider.getNewExtension(name,
                    com.chua.common.support.ai.audio.AudioClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
            assertNotNull(client.listModels(), name + ": listModels 不得返回 null");
            for (String id : client.listModels()) {
                assertNotNull(id, name + ": listModels 不得含 null");
                assertTrue(!id.isBlank(), name + ": listModels 不得含空白 id");
            }
        }
        VirtualClient openai = provider.getNewExtension("openai",
                com.chua.common.support.ai.audio.AudioClientSetting.builder()
                        .provider("openai").appKey("portal-test-key").build());
        assertNotNull(openai);
        assertEquals(3, openai.listModels().size(), "OpenAI ASR 必须声明 3 个模型: " + openai.listModels());
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空转写冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        VirtualClient client = VirtualClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(client);
        client.audio(new byte[64]);
        assertThrows(RuntimeException.class, client::transcribe);
    }

    /**
     * 真实 HTTP 链路：本地桩以 multipart 响应 text，客户端必须收敛为业务结论
     * （路径/model/认证头一并断言；音频字节走 {@code audio(byte[])} 入口）。
     */
    @Test
    void transcribeOverStubServerConvergesTranscript() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .on("/v1/audio/transcriptions", "{\"text\":\"门户测试转写\"}")) {
            String baseUrl = stub.start();
            VirtualClient client = VirtualClient.create(
                    com.chua.common.support.ai.audio.AudioClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            String text = client.audio(new byte[]{(byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46})
                    .transcribe();
            assertEquals("/v1/audio/transcriptions", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("whisper-1"),
                    "请求体必须含默认模型: " + stub.allBodies());
            assertEquals("门户测试转写", text, "转写文本必须收敛");
        }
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
