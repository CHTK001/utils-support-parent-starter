package com.chua.openai.support.portal;

import com.chua.common.support.ai.audio.TextToAudioClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TextToAudioClient}（TTS）门户真跑测试（落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表（仅 openai-starter 的 6 个兼容别名）、
 * 带参取用形态、未知 provider 显式不可用、能力声明非空无空白 id、
 * 远端不可达必抛异常，以及经本地 HttpServer 桩的真实 HTTP 链路
 * （二进制音频往返字节保真 + 请求体断言）。</p>
 *
 * <p><b>未实测</b>：真实远端合成（需要有效凭据与外网）；本地 ONNX/sherpa 实现
 * （不在本模块 classpath 上）。</p>
 */
class TextToAudioClientPortalTest {

    /**
     * 门户必须注册的 provider 名（openai-starter 的实现族）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "GITEE", "GITHUB", "OPENAI", "OPENAI-TTS", "SENSETIME", "SILICONFLOW");

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryTextToAudioProvider() {
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(6, names.size(), "TTS provider 注册数: " + names);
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
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            TextToAudioClient client = provider.getNewExtension(name,
                    com.chua.common.support.ai.audio.TextToAudioClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__",
                com.chua.common.support.ai.audio.TextToAudioClientSetting.builder()
                        .provider("__no_such_provider__").appKey("k").build()));
        assertNull(TextToAudioClient.create("__no_such_provider__", "k"));
    }

    /**
     * 能力声明必须结构良好；声明了模型的实现不得出现空白 id。
     */
    @Test
    void capabilityDeclarationsAreWellFormed() {
        ServiceProvider<TextToAudioClient> provider = ServiceProvider.of(TextToAudioClient.class);
        for (String name : provider.getExtensions()) {
            TextToAudioClient client = provider.getNewExtension(name,
                    com.chua.common.support.ai.audio.TextToAudioClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
            assertNotNull(client.listModels(), name + ": listModels 不得返回 null");
            for (String id : client.listModels()) {
                assertNotNull(id, name + ": listModels 不得含 null");
                assertTrue(!id.isBlank(), name + ": listModels 不得含空白 id");
            }
        }
        TextToAudioClient openai = provider.getNewExtension("openai",
                com.chua.common.support.ai.audio.TextToAudioClientSetting.builder()
                        .provider("openai").appKey("portal-test-key").build());
        assertNotNull(openai);
        assertEquals(3, openai.listModels().size(), "OpenAI TTS 必须声明 3 个模型: " + openai.listModels());
        assertTrue(openai.listModels().contains("tts-1"), "OpenAI TTS 必须声明 tts-1");
    }

    /**
     * 真实 HTTP 链路：本地桩以二进制音频响应，合成结果必须字节保真，
     * 请求路径/请求体/认证头与默认模型/发音人一并断言。
     */
    @Test
    void synthesizeOverStubServerPreservesAudioBytes() throws Exception {
        byte[] audio = new byte[]{(byte) 0x49, (byte) 0x44, (byte) 0x33, 0x01, 0x02, 0x03, 0x04, 0x05};
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .onBinary("/v1/audio/speech", audio)) {
            String baseUrl = stub.start();
            TextToAudioClient client = TextToAudioClient.create(
                    com.chua.common.support.ai.audio.TextToAudioClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            byte[] result = client.synthesize("门户测试合成");
            assertEquals("/v1/audio/speech", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("门户测试合成"), "请求体必须含原文: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("\"model\":\"tts-1\""),
                    "请求体必须含默认模型: " + stub.allBodies());
            assertTrue(java.util.Arrays.equals(audio, result), "音频字节必须原样往返");
        }
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空音频冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        TextToAudioClient client = TextToAudioClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.synthesize("hello"));
    }
}
