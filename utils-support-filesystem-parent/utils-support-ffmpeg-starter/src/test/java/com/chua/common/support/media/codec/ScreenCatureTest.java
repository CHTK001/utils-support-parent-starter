package com.chua.common.support.media.codec;

import com.chua.common.support.spi.ServiceProvider;
import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScreenCature} 门户测试：Robot 采集器的注册与采集口径。
 *
 * <p>门户入口 = SPI 按类名取 {@code robotscreencapture} 实现后
 * {@code init/grabFrame}（索引为裸类名，{@code getExtensions} 大写列举）。
 * 本机无显示器时探针实测：{@code init} 回 true 并锁定请求尺寸、
 * {@code grabFrame} 在无头环境回 {@code null}（契约"失败返回空"口径），
 * 本类按此真实口径断言：不抛异常冒充成功、不伪造帧。
 * 有桌面环境时 grab 返回非空帧的分支一并兼容。</p>
 */
class ScreenCatureTest {

    @Test
    void robotCaptureIsRegistered() {
        Set<String> names = ServiceProvider.of(ScreenCature.class).getExtensions();
        assertTrue(names.contains("ROBOTSCREENCAPTURE"),
                "注册表必须含 ROBOTSCREENCAPTURE，实际 " + names);
        ScreenCature capture = ServiceProvider.of(ScreenCature.class).getExtension("robotscreencapture");
        assertNotNull(capture);
        assertEquals(RobotScreenCapture.class, capture.getClass());
        assertNull(ServiceProvider.of(ScreenCature.class).getExtension("no-such-capture"),
                "未知实现必须返回 null");
    }

    @Test
    void initLocksSizeAndGrabIsExplicit() {
        ScreenCature capture = new RobotScreenCapture();
        try {
            assertEquals(0, capture.getWidth(), "未 init 前宽度必须为 0");
            boolean initialized = capture.init(320, 240, 15);
            if (initialized) {
                assertEquals(320, capture.getWidth(), "init 后宽度必须锁定为请求值");
                assertEquals(240, capture.getHeight(), "init 后高度必须锁定为请求值");
                Frame frame = capture.grabFrame();
                // 无头环境契约口径为 null（失败返回空）；有桌面时必须是非空帧
                assertTrue(frame == null || frame.image != null,
                        "grabFrame 必须返回空或带图像数据的帧，不得返回半成品");
            }
        } finally {
            capture.close();
        }
    }
}
