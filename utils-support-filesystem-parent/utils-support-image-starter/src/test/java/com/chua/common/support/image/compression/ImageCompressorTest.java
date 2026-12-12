package com.chua.common.support.image.compression;

import com.chua.common.support.image.compression.CompressLevel;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageCompressor} 门户测试：tinypng 与 zipic 两引擎对真实 PNG 的压缩。
 *
 * <p>门户入口 = SPI 按名取实现（{@code tinypng} / {@code zipic}，zipic 另有别名 zippic，
 * {@code getNewExtension} 大小写不敏感）。断言落在业务结论上：注册表、引擎名与格式支持、
 * 真实 PNG（ImageIO 生成）压缩后体积严格变小且结果可再解码为同尺寸图、流式与字节数组
 * 入口结果一致、坏输入显式失败、参数 record 的质量范围与等级派生。</p>
 *
 * <p>注：压缩率只断言「严格变小」不断言具体数值（实现参数微调不应让测试变红）。</p>
 */
class ImageCompressorTest {

    private static byte[] pngBytes() throws Exception {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                image.setRGB(x, y, (x * 4 << 16) | (y * 4 << 8) | 128);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static ImageCompressor engine(String name) {
        ImageCompressor compressor = ServiceProvider.of(ImageCompressor.class).getNewExtension(name);
        assertNotNull(compressor, "引擎 " + name + " 必须能 SPI 取到");
        return compressor;
    }

    @Test
    void tinyPngAndZipicAreRegistered() {
        Set<String> names = ServiceProvider.of(ImageCompressor.class).getExtensions();
        assertTrue(names.contains("TINYPNG"), "注册表必须含 TINYPNG，实际 " + names);
        assertTrue(names.contains("ZIPIC"), "注册表必须含 ZIPIC，实际 " + names);
        assertTrue(names.contains("ZIPPIC"), "注册表必须含 ZIPIC 别名 ZIPPIC，实际 " + names);
        assertNull(ServiceProvider.of(ImageCompressor.class).getExtension("no-such-engine"),
                "未知引擎必须返回 null");
        assertEquals("tinypng", engine("tinypng").name());
        assertEquals("zipic", engine("zipic").name());
        assertEquals("zipic", engine("zippic").name(), "zippic 必须是 zipic 的别名（同一实现）");
        assertEquals(engine("tinypng").getClass(), engine("TINYPNG").getClass(),
                "getNewExtension 大小写不敏感");
    }

    @Test
    void bothEnginesSupportPngCaseInsensitively() {
        for (String name : new String[]{"tinypng", "zipic"}) {
            ImageCompressor compressor = engine(name);
            assertTrue(compressor.supports("png"), name + " 必须支持 png");
            assertTrue(compressor.supports("PNG"), name + " 的 supports 必须忽略大小写");
            assertTrue(compressor.supportedFormats().contains("png"), name + " 的格式集合必须含 png");
            assertTrue(compressor.supportedFormats().contains("jpeg"), name + " 的格式集合必须含 jpeg");
        }
    }

    @Test
    void tinyPngCompressesRealPngSmallerAndDecodable() throws Exception {
        byte[] png = pngBytes();
        CompressResult result = engine("tinypng").compress(png, CompressOptions.of("png"));
        assertEquals("png", result.format());
        assertEquals("tinypng", result.engine());
        assertEquals(png.length, result.originalSize());
        assertTrue(result.compressedSize() < png.length,
                "压缩后必须严格变小：原始 " + png.length + "，压缩后 " + result.compressedSize());
        assertTrue(result.savedRatio() > 0, "节省比例必须为正");
        assertEquals(64, result.sourceSize());
        assertEquals(64, result.sourceHeight());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(result.data()));
        assertNotNull(decoded, "压缩结果必须仍可被 ImageIO 解码");
        assertEquals(64, decoded.getWidth());
        assertEquals(64, decoded.getHeight());
    }

    @Test
    void zipicCompressesRealPngSmaller() throws Exception {
        byte[] png = pngBytes();
        CompressResult result = engine("zipic").compress(png, CompressOptions.of("png"));
        assertEquals("png", result.format());
        assertEquals("zipic", result.engine());
        assertTrue(result.compressedSize() < png.length,
                "压缩后必须严格变小：原始 " + png.length + "，压缩后 " + result.compressedSize());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(result.data()));
        assertNotNull(decoded, "压缩结果必须仍可被 ImageIO 解码");
        assertEquals(64, decoded.getWidth());
    }

    @Test
    void streamEntryMatchesByteEntry() throws Exception {
        byte[] png = pngBytes();
        ImageCompressor tiny = engine("tinypng");
        CompressResult byBytes = tiny.compress(png, CompressOptions.of("png"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompressResult byStream = tiny.compress(new ByteArrayInputStream(png), out, CompressOptions.of("png"));
        assertArrayEquals(byBytes.data(), out.toByteArray(), "流式输出必须与字节数组入口逐字节一致");
        assertEquals(byBytes.compressedSize(), byStream.compressedSize());
    }

    @Test
    void unrecognizableInputFailsExplicitly() {
        ImageCompressor tiny = engine("tinypng");
        assertThrows(IOException.class,
                () -> tiny.compress(new byte[]{1, 2, 3}, CompressOptions.of("png")),
                "无法识别的图片必须显式抛 IOException，不得返回假结果");
    }

    @Test
    void optionsValidateQualityAndDeriveByLevel() {
        assertThrows(IllegalArgumentException.class, () -> CompressOptions.of("png").quality(101),
                "quality 超出 1~100 必须在构造期拒绝");
        assertEquals(0, CompressOptions.of("png", CompressLevel.L0).maxColors(),
                "L0 必须不量化（色数 0）");
        assertEquals(32, CompressOptions.of("png", CompressLevel.L6).maxColors(),
                "L6 必须派生 32 色上限");
        assertEquals(256, CompressOptions.of("png").maxColors(),
                "默认等级 L2 必须派生 256 色上限");
        assertTrue(CompressOptions.of("png").isQuantized(), "默认等级必须量化");
    }
}
