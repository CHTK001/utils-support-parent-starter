package com.chua.image.support.turbojpeg;

import com.chua.common.support.codec.image.ImageEncoder;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageEncoder} 门户测试：TurboJPEG 注册与编码口径。
 *
 * <p>门户入口 = SPI 按名取 {@code turbojpeg}（别名 tj/libjpeg-turbo 同实现）
 * 后 {@code encode(image, quality)}。真实编码需 libjpeg-turbo 原生库
 * （C 级，本机未装时探针实测抛 {@code CodecException} 点名原生库缺失），
 * 本类断言：注册表含三名、别名同实现类、未知实现回 {@code null}；
 * 有原生库时编码产物是可读回的 JPEG 且尺寸一致，无原生库时失败信息
 * 可定位到 libjpeg-turbo。真实编码质量数值随原生库版本变化，不硬编码字节数。</p>
 */
class ImageEncoderTest {

    @Test
    void turboJpegEncoderIsRegistered() {
        Set<String> names = ServiceProvider.of(ImageEncoder.class).getExtensions();
        assertTrue(names.contains("TURBOJPEG"), "注册表必须含 TURBOJPEG，实际 " + names);
        assertTrue(names.contains("TJ"), "注册表必须含 TJ 别名，实际 " + names);
        assertTrue(names.contains("LIBJPEG-TURBO"), "注册表必须含 LIBJPEG-TURBO 别名，实际 " + names);

        ImageEncoder encoder = ServiceProvider.of(ImageEncoder.class).getExtension("turbojpeg");
        assertNotNull(encoder);
        assertEquals(TurboJpegImageEncoder.class, encoder.getClass());
        assertEquals(encoder.getClass(), ServiceProvider.of(ImageEncoder.class).getExtension("tj").getClass(),
                "tj 别名必须与 turbojpeg 同实现类");
        assertNull(ServiceProvider.of(ImageEncoder.class).getExtension("no-such-encoder"),
                "未知实现必须返回 null");
    }

    @Test
    void encodeIsExplicitAboutNativeAvailability() throws Exception {
        ImageEncoder encoder = ServiceProvider.of(ImageEncoder.class).getExtension("turbojpeg");
        assertNotNull(encoder);
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        try {
            byte[] encoded = encoder.encode(image);
            assertNotNull(encoded);
            assertTrue(encoded.length > 2 && (encoded[0] & 0xFF) == 0xFF && (encoded[1] & 0xFF) == 0xD8,
                    "JPEG 产物必须以 FFD8 开头");
            BufferedImage back = ImageIO.read(new ByteArrayInputStream(encoded));
            assertNotNull(back, "编码产物必须可读回");
            assertEquals(16, back.getWidth());
            assertEquals(16, back.getHeight());
        } catch (RuntimeException e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("libjpeg") || hint.contains("turbojpeg") || hint.contains("native"),
                    "无原生库时失败信息必须可定位，实际 " + hint);
        }
    }
}
