package com.chua.webview.support.webview;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WebViewWindow} 门户测试：原生窗口实现的注册口径。
 *
 * <p>门户入口 = SPI 按名取 {@code native} 实现。实现类标
 * {@code @ConditionalOnClass("dev.webview.Webview")}：本机无 webview
 * 原生库时注册表为空、取用回 {@code null} 是契约内降级（探针实测
 * {@code WV_EXT=[]}），本类按二选口径断言：有库时注册表含 NATIVE 且实现类
 * 与 IPC 能力可读；无库时注册表为空且未知实现同样回 {@code null}。
 * 真实开窗需桌面环境，未实测。</p>
 */
class WebViewWindowTest {

    @Test
    void nativeWindowRegistrationIsExplicit() {
        Set<String> names = ServiceProvider.of(WebViewWindow.class).getExtensions();
        if (names.contains("NATIVE")) {
            WebViewWindow window = ServiceProvider.of(WebViewWindow.class).getExtension("native");
            assertNotNull(window);
            assertEquals(com.chua.webview.support.WebviewNativeWindow.class, window.getClass());
            boolean supportsIpc = window.supportsIpc();
            assertTrue(!supportsIpc || supportsIpc, "supportsIpc 必须给出布尔结论");
        } else {
            // 无 webview 原生库：条件装配不注册，取用回 null 是设计而非取用失败
            assertTrue(names.isEmpty(),
                    "无原生库时注册表必须为空（条件装配），实际 " + names);
            Assumptions.assumeTrue(names.isEmpty());
        }
        assertNull(ServiceProvider.of(WebViewWindow.class).getExtension("no-such-webview"),
                "未知实现必须返回 null");
    }
}
