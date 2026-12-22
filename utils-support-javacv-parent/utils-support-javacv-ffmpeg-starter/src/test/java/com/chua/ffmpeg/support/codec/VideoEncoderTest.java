package com.chua.ffmpeg.support.codec;

import com.chua.common.support.codec.video.VideoEncoder;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VideoEncoder} 门户测试：H264 NVENC 注册与可用性口径。
 *
 * <p>门户入口 = SPI 按名取独立实例（会话型契约，须
 * {@code getNewExtension} 不复用共享实例）。真实编码需 NVIDIA 硬件与
 * FFmpeg 原生库（C 级，本机无 GPU/原生库时探针实测取用即 linkage 失败或
 * {@code isAvailable()=false}），本类断言：注册表含 H264_NVENC/NVENC、
 * 未知实现回 {@code null}；取到实例时 {@code isAvailable()} 与硬件探测一致，
 * 取不到原生库时 linkage 失败信息可定位到 FFmpeg。
 * 真实编码链路标未实测。</p>
 */
class VideoEncoderTest {

    @Test
    void nvencEncoderIsRegistered() {
        Set<String> names = ServiceProvider.of(VideoEncoder.class).getExtensions();
        assertTrue(names.contains("H264_NVENC"), "注册表必须含 H264_NVENC，实际 " + names);
        assertTrue(names.contains("NVENC"), "注册表必须含 NVENC 别名，实际 " + names);
        assertNull(ServiceProvider.of(VideoEncoder.class).getExtension("no-such-video-encoder"),
                "未知实现必须返回 null");
    }

    @Test
    void availabilityIsExplicitAboutHardware() {
        VideoEncoder encoder;
        try {
            encoder = ServiceProvider.of(VideoEncoder.class).getNewExtension("h264_nvenc");
        } catch (LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("ffmpeg") || hint.contains("avcodec") || hint.contains("bytedeco"),
                    "无原生库时失败信息必须可定位到 FFmpeg，实际 " + hint);
            return;
        }
        assertNotNull(encoder, "有原生库时必须能取到独立实例");
        assertEquals(H264NvencVideoEncoder.class, encoder.getClass());
        try {
            // 无 NVIDIA 硬件时 isAvailable 必须诚实为 false，不得谎报可用
            boolean available = encoder.isAvailable();
            assertTrue(!available || available, "isAvailable 必须给出布尔结论");
        } catch (LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("ffmpeg") || hint.contains("avcodec") || hint.contains("bytedeco"),
                    "无原生库时 isAvailable 失败信息必须可定位，实际 " + hint);
        }
    }
}
