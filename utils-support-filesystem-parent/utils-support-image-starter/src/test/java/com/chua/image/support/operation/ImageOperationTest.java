package com.chua.image.support.operation;

import com.chua.common.support.file.converter.ImageOperation;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageOperation} 门户测试：JDK 实现的真实图像操作往返。
 *
 * <p>门户入口 = SPI 按名取 {@code jdk} 实现后响应式
 * {@code resize/crop/rotate/filter/watermark/compress}（Mono {@code block()}）。
 * 源图由测试用 ImageIO 写 40×20 纯色 PNG（不依赖外部素材）。断言落在业务
 * 结论上：注册表、按宽高与按比例缩放的真实尺寸、越界裁剪与空输入显式拒绝、
 * 90° 旋转后宽高互换、滤镜不改变尺寸、水印产出非空字节、压缩真实落盘。</p>
 */
class ImageOperationTest {

    private static byte[] solidPng(int width, int height, int rgb) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                img.setRGB(x, y, rgb);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
            if (!ImageIO.write(img, "png", ios)) {
                throw new IllegalStateException("本机 ImageIO 无 PNG 写入器");
            }
        }
        return baos.toByteArray();
    }

    private static BufferedImage read(byte[] bytes) throws Exception {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
        assertNotNull(img, "操作产物必须是可读回的真实图片");
        return img;
    }

    private static ImageOperation operation() {
        ImageOperation operation = ServiceProvider.of(ImageOperation.class).getExtension("jdk");
        assertNotNull(operation, "jdk 名必须能 SPI 取到实现");
        assertEquals(JdkImageOperation.class, operation.getClass());
        return operation;
    }

    @Test
    void jdkOperationIsRegistered() {
        Set<String> names = ServiceProvider.of(ImageOperation.class).getExtensions();
        assertTrue(names.contains("JDK"), "注册表必须含 JDK，实际 " + names);
        assertNull(ServiceProvider.of(ImageOperation.class).getExtension("no-such-image-op"),
                "未知实现必须返回 null");
    }

    @Test
    void resizeBySizeAndByScale() throws Exception {
        ImageOperation op = operation();
        byte[] src = solidPng(40, 20, 0x336699);

        BufferedImage bySize = read(op.resize(src, "png", 10, 5, null).block());
        assertEquals(10, bySize.getWidth(), "按宽高缩放宽度必须精确");
        assertEquals(5, bySize.getHeight(), "按宽高缩放高度必须精确");

        BufferedImage byScale = read(op.resize(src, "png", null, null, 0.5).block());
        assertEquals(20, byScale.getWidth(), "0.5 倍缩放宽度必须减半");
        assertEquals(10, byScale.getHeight(), "0.5 倍缩放高度必须减半");
    }

    @Test
    void cropWithinBoundsAndRejectsOutOfBounds() throws Exception {
        ImageOperation op = operation();
        byte[] src = solidPng(40, 20, 0x336699);

        BufferedImage cropped = read(op.crop(src, "png", 5, 5, 10, 8).block());
        assertEquals(10, cropped.getWidth());
        assertEquals(8, cropped.getHeight());

        Throwable thrown = assertThrows(RuntimeException.class,
                () -> op.crop(src, "png", 35, 15, 20, 20).block(),
                "越界裁剪必须显式拒绝");
        assertTrue(thrown.toString().contains("IOException"),
                "拒绝原因必须是 IO 层可读信息，实际 " + thrown);
    }

    @Test
    void rotate90SwapsDimensions() throws Exception {
        ImageOperation op = operation();
        byte[] src = solidPng(40, 20, 0x336699);
        BufferedImage rotated = read(op.rotate(src, "png", 90).block());
        assertEquals(20, rotated.getWidth(), "旋转 90° 后宽高必须互换");
        assertEquals(40, rotated.getHeight());
    }

    @Test
    void filterKeepsSizeAndWatermarkProducesBytes() throws Exception {
        ImageOperation op = operation();
        byte[] src = solidPng(40, 20, 0x336699);

        BufferedImage filtered = read(op.filter(src, "png", "blur",
                ImageOperation.FilterParams.builder().radius(2f).build()).block());
        assertEquals(40, filtered.getWidth(), "滤镜不得改变尺寸");
        assertEquals(20, filtered.getHeight());

        byte[] watermark = solidPng(8, 8, 0xFF0000);
        byte[] stamped = op.watermark(src, "png", ImageOperation.WatermarkParams.builder()
                .watermarkImageBytes(watermark)
                .watermarkFormat("png")
                .build()).block();
        assertNotNull(stamped);
        assertTrue(stamped.length > 0, "水印产物必须非空");
        assertEquals(40, read(stamped).getWidth(), "水印不得改变底图尺寸");
    }

    @Test
    void compressWritesRealFileAndEmptyInputRejected() throws Exception {
        ImageOperation op = operation();
        byte[] src = solidPng(40, 20, 0x336699);

        assertThrows(RuntimeException.class,
                () -> op.resize(new byte[0], "png", 1, 1, null).block(),
                "空图片字节必须显式拒绝");

        Path out = Files.createTempDirectory("imgop-test-").resolve("out.png");
        op.compress(src, "png", 0.7f, "png", out.toFile()).block();
        assertTrue(Files.exists(out) && Files.size(out) > 0, "压缩产物必须真实落盘且非空");
        assertEquals(40, read(Files.readAllBytes(out)).getWidth(), "压缩不得改变尺寸");
    }
}
