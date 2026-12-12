package com.chua.ffmpeg.support.processor.javacv;

import com.chua.common.support.media.ffmpeg.FFmpegProcessor;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FFmpegProcessor} 门户测试：JavaCV 注册与无原生显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code javacv} 实现后 {@code convertVideo}。
 * 真实转码需 FFmpeg 原生库（C 级，本机未装时探针实测抛
 * {@code IllegalStateException} 点名 avutil 缺失），本类断言：注册表含
 * JAVACV、未知实现回 {@code null}、缺失输入文件时转换显式失败。
 * jaffree 一侧在 ffmpeg-starter 同契约的另一实现承载，真实转码标未实测。</p>
 */
class FFmpegProcessorTest {

    @Test
    void javacvProcessorIsRegistered() {
        Set<String> names = ServiceProvider.of(FFmpegProcessor.class).getExtensions();
        assertTrue(names.contains("JAVACV"), "注册表必须含 JAVACV，实际 " + names);
        FFmpegProcessor processor = ServiceProvider.of(FFmpegProcessor.class).getExtension("javacv");
        assertNotNull(processor);
        assertEquals(JavaCVFFmpegProcessor.class, processor.getClass());
        assertNull(ServiceProvider.of(FFmpegProcessor.class).getExtension("no-such-ffmpeg"),
                "未知实现必须返回 null");
    }

    @Test
    void convertMissingInputFailsExplicitly(@TempDir Path dir) {
        FFmpegProcessor processor = ServiceProvider.of(FFmpegProcessor.class).getExtension("javacv");
        assertNotNull(processor);
        Throwable thrown = assertThrows(Throwable.class,
                () -> processor.convertVideo(dir.resolve("missing.mp4").toFile(),
                        dir.resolve("out.mp4").toFile(), "mp4"),
                "缺失输入文件/原生库时转换必须显式失败，不得静默产出空文件");
        assertTrue(thrown instanceof IOException || thrown instanceof IllegalStateException
                        || thrown instanceof LinkageError,
                "失败类型必须是 IO/状态/linkage 显式失败，实际 " + thrown.getClass().getSimpleName());
    }
}
