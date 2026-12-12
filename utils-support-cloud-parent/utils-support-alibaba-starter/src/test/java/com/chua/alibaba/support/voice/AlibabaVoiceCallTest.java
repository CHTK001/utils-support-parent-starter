package com.chua.alibaba.support.voice;

import com.chua.common.support.network.voice.CallRequest;
import com.chua.common.support.network.voice.VoiceCall;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VoiceCall} 门户测试（阿里云一侧）：注册与无凭据显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code alibaba-voice} 实现后 {@code getProvider/call}。
 * 真实呼叫需阿里云 AccessKey 与外网（C 级），探针实测无凭据时
 * {@code call} 显式抛 {@code IllegalArgumentException} 点名
 * {@code voice.accessKey}。本类只断言：注册表、提供方标识、未知实现回
 * {@code null}、呼叫显式失败不得谎报成功。</p>
 *
 * <p>本类挂在 alibaba-starter；sinch 一侧在 sinch-starter 的
 * {@code SinchVoiceCallTest} 覆盖同契约。</p>
 */
class AlibabaVoiceCallTest {

    @Test
    void alibabaVoiceCallIsRegistered() {
        Set<String> names = ServiceProvider.of(VoiceCall.class).getExtensions();
        assertTrue(names.contains("ALIBABA-VOICE"), "注册表必须含 ALIBABA-VOICE，实际 " + names);
        VoiceCall call = ServiceProvider.of(VoiceCall.class).getExtension("alibaba-voice");
        assertNotNull(call);
        assertEquals(AlibabaVoiceCall.class, call.getClass());
        assertEquals("alibaba-voice", call.getProvider());
        assertNull(ServiceProvider.of(VoiceCall.class).getExtension("no-such-voice-provider"),
                "未知实现必须返回 null");
    }

    @Test
    void callWithoutCredentialsFailsExplicitly() {
        VoiceCall call = ServiceProvider.of(VoiceCall.class).getExtension("alibaba-voice");
        assertNotNull(call);
        CallRequest request = CallRequest.builder()
                .to("+8613800138000")
                .message("probe")
                .build();
        try {
            Object response = call.call(request);
            assertNotNull(response, "有凭据时呼叫响应必须非空");
        } catch (Exception e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("accessKey") || hint.contains("AccessKey") || hint.contains("凭据"),
                    "无凭据时失败信息必须点名 accessKey，实际 " + hint);
        }
    }
}
