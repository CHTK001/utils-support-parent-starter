package com.chua.apng.support.converter;

import com.chua.common.support.file.converter.ConvertFileSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConvertFileSystem} 门户测试：APNG/GIF 双向真实往返。
 *
 * <p>门户入口 = SPI 按名取 {@code gif2apng}/{@code apng2gif} 后
 * {@code convert(File, File)}。源 GIF 由测试用 ImageIO 写一张纯色图（16×16），
 * 不依赖外部素材。断言落在业务结论上：注册表、两实现的类型标识与支持类型、
 * GIF→APNG 产出真 PNG 魔数文件、APNG→GIF 产出真 GIF89a 文件、
 * 非法输入显式抛 {@code IOException} 而不静默产出空文件。</p>
 */
class ConvertFileSystemTest {

    private static void writeSolidGif(Path out, int rgb) throws Exception {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, rgb);
            }
        }
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(Files.newOutputStream(out))) {
            if (!ImageIO.write(img, "gif", ios)) {
                throw new IllegalStateException("本机 ImageIO 无 GIF 写入器");
            }
        }
    }

    private static String head(Path file, int n) throws Exception {
        byte[] all = Files.readAllBytes(file);
        return new String(all, 0, Math.min(n, all.length), StandardCharsets.ISO_8859_1);
    }

    @Test
    void apngConvertersAreRegistered() {
        Set<String> names = ServiceProvider.of(ConvertFileSystem.class).getExtensions();
        assertTrue(names.contains("GIF2APNG"), "注册表必须含 GIF2APNG，实际 " + names);
        assertTrue(names.contains("APNG2GIF"), "注册表必须含 APNG2GIF，实际 " + names);

        ConvertFileSystem toApng = ServiceProvider.of(ConvertFileSystem.class).getExtension("gif2apng");
        ConvertFileSystem toGif = ServiceProvider.of(ConvertFileSystem.class).getExtension("apng2gif");
        assertNotNull(toApng);
        assertNotNull(toGif);
        assertEquals(GifToApngConvertFileSystem.class, toApng.getClass());
        assertEquals(ApngToGifConvertFileSystem.class, toGif.getClass());
        assertEquals("apng", toApng.type());
        assertEquals("gif", toGif.type());
    }

    @Test
    void gifToApngThenBackToGifRoundTrips(@TempDir Path dir) throws Exception {
        Path gif = dir.resolve("in.gif");
        writeSolidGif(gif, 0x336699);
        assertEquals("GIF89a", head(gif, 6), "源文件必须是真 GIF89a");

        ConvertFileSystem toApng = ServiceProvider.of(ConvertFileSystem.class).getExtension("gif2apng");
        assertTrue(Arrays.stream(toApng.supportedTypes())
                        .anyMatch(s -> "gif".equals(s.sourceFormat()) && "apng".equals(s.targetFormat())),
                "gif2apng 必须声明 gif→apng 支持");
        Path apng = dir.resolve("out.png");
        toApng.convert(gif.toFile(), apng.toFile());
        assertTrue(Files.exists(apng) && Files.size(apng) > 0, "APNG 输出必须真实落盘且非空");
        byte[] magic = Files.readAllBytes(apng);
        assertEquals((byte) 0x89, magic[0], "APNG 输出首字节必须是 PNG 魔数 0x89");
        assertEquals("PNG", new String(magic, 1, 3, StandardCharsets.US_ASCII),
                "APNG 输出必须是真 PNG（APNG 是 PNG 扩展）");

        ConvertFileSystem toGif = ServiceProvider.of(ConvertFileSystem.class).getExtension("apng2gif");
        Path back = dir.resolve("back.gif");
        toGif.convert(apng.toFile(), back.toFile());
        assertTrue(Files.exists(back) && Files.size(back) > 0, "回转 GIF 必须真实落盘且非空");
        assertEquals("GIF89a", head(back, 6), "回转产物必须是真 GIF89a");
    }

    @Test
    void invalidInputFailsExplicitly(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.bin");
        Files.write(bad, new byte[]{1, 2, 3, 4, 5});
        ConvertFileSystem toApng = ServiceProvider.of(ConvertFileSystem.class).getExtension("gif2apng");
        IOException thrown = assertThrows(IOException.class,
                () -> toApng.convert(bad.toFile(), dir.resolve("bad.png").toFile()),
                "非法 GIF 输入必须显式失败，不得静默产出空文件");
        assertTrue(thrown.getMessage().contains("GIF"),
                "失败信息必须可读定位，实际 " + thrown.getMessage());
    }
}
