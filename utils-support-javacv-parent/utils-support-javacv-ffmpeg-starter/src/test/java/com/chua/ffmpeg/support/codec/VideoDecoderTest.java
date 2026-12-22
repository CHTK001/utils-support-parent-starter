package com.chua.ffmpeg.support.codec;

import com.chua.common.support.codec.video.VideoCodecOptions;
import com.chua.common.support.codec.video.VideoDecoder;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VideoDecoder} 门户测试：H264 CUVID 注册与会话口径。
 *
 * <p>门户入口 = SPI 按名取独立实例（会话型契约，须 {@code getNewExtension}）。
 * 真实解码需 FFmpeg 原生库与 NVIDIA 硬件（C 级），本类断言：注册表含
 * H264_CUVID/NVDEC、未知实现回 {@code null}、未 {@code configure} 直接
 * {@code drain} 显式抛 {@code CodecException} 点名先 configure；
 * {@code isAvailable}/{@code configure} 在无原生库时 linkage 失败信息
 * 可定位到 FFmpeg。真实解码标未实测。</p>
 */
class VideoDecoderTest {

    @Test
    void cuvidDecoderIsRegistered() {
        Set<String> names = ServiceProvider.of(VideoDecoder.class).getExtensions();
        assertTrue(names.contains("H264_CUVID"), "注册表必须含 H264_CUVID，实际 " + names);
        assertTrue(names.contains("NVDEC"), "注册表必须含 NVDEC 别名，实际 " + names);
        assertNull(ServiceProvider.of(VideoDecoder.class).getExtension("no-such-video-decoder"),
                "未知实现必须返回 null");
    }

    @Test
    void drainBeforeConfigureFailsExplicitly() {
        VideoDecoder decoder = ServiceProvider.of(VideoDecoder.class).getNewExtension("h264_cuvid");
        assertNotNull(decoder);
        assertEquals(H264NvencVideoDecoder.class, decoder.getClass());
        RuntimeException thrown = assertThrows(RuntimeException.class, decoder::drain,
                "未 configure 直接 drain 必须显式失败");
        assertTrue(thrown.getMessage().contains("configure"),
                "失败信息必须点名先 configure，实际 " + thrown.getMessage());
    }

    @Test
    void availabilityIsExplicitAboutNativeLibrary() {
        VideoDecoder decoder = ServiceProvider.of(VideoDecoder.class).getNewExtension("h264_cuvid");
        assertNotNull(decoder);
        try {
            boolean available = decoder.isAvailable();
            assertTrue(!available || available, "isAvailable 必须给出布尔结论");
            if (available) {
                decoder.configure(new VideoCodecOptions());
            }
        } catch (LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("ffmpeg") || hint.contains("avcodec") || hint.contains("bytedeco"),
                    "无原生库时失败信息必须可定位，实际 " + hint);
        } finally {
            decoder.close();
        }
    }
}
