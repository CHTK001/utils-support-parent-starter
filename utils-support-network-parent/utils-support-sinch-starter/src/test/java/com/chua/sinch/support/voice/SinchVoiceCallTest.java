package com.chua.sinch.support.voice;

import com.chua.common.support.network.voice.CallRequest;
import com.chua.common.support.network.voice.VoiceCall;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VoiceCall} 门户测试（Sinch 一侧）：注册与无 SDK 显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code sinch} 实现后 {@code getProvider/call}。
 * 真实呼叫需 Sinch 凭据与外网（C 级），且本实现探针实测在无 sinch-sdk 时
 * {@code call} 显式抛 {@code UnsupportedOperationException} 点名缺失 SDK。
 * 本类只断言：注册表、提供方标识、未知实现回 {@code null}、呼叫显式失败
 * 不得谎报成功（有 SDK+凭据时断言返回非空响应对象）。</p>
 *
 * <p>本类挂在 sinch-starter；alibaba-voice 一侧在 alibaba-starter 的
 * {@code AlibabaVoiceCallTest} 覆盖同契约。</p>
 */
class SinchVoiceCallTest {

    @Test
    void sinchVoiceCallIsRegistered() {
        Set<String> names = ServiceProvider.of(VoiceCall.class).getExtensions();
        assertTrue(names.contains("SINCH"), "注册表必须含 SINCH，实际 " + names);
        VoiceCall call = ServiceProvider.of(VoiceCall.class).getExtension("sinch");
        assertNotNull(call);
        assertEquals(SinchVoiceCall.class, call.getClass());
        assertEquals("sinch", call.getProvider());
        assertNull(ServiceProvider.of(VoiceCall.class).getExtension("no-such-voice-provider"),
                "未知实现必须返回 null");
    }

    @Test
    void callWithoutSdkFailsExplicitly() {
        VoiceCall call = ServiceProvider.of(VoiceCall.class).getExtension("sinch");
        assertNotNull(call);
        CallRequest request = CallRequest.builder()
                .to("+8613800138000")
                .message("probe")
                .build();
        // 无 SDK/凭据时必须显式抛错；有完整装配时返回非空响应——二选一显式口径
        try {
            Object response = call.call(request);
            assertNotNull(response, "有完整装配时呼叫响应必须非空");
        } catch (Exception e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("sinch") || hint.contains("Sinch") || hint.contains("SDK")
                            || hint.contains("凭据") || hint.contains("accessKey"),
                    "无装配时失败信息必须可定位，实际 " + hint);
        }
    }
}
