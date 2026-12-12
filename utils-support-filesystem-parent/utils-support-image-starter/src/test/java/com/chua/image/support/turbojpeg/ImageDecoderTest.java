package com.chua.image.support.turbojpeg;

import com.chua.common.support.codec.image.ImageDecoder;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageDecoder} 门户测试：TurboJPEG 注册与原生可用性口径。
 *
 * <p>门户入口 = SPI 按名取 {@code turbojpeg}（别名 tj/libjpeg-turbo 同实现）
 * 后 {@code decode/probeDimension}。真实解码需 libjpeg-turbo 原生库
 * （C 级，本机未装时探针实测抛 {@code CodecException} 点名原生库缺失），
 * 本类断言：注册表含三名、别名同实现类、未知实现回 {@code null}；
 * 有原生库时解码尺寸与探测尺寸一致，无原生库时失败信息可定位。
 * 真实解码像素随原生库版本变化，不硬编码字节数。</p>
 */
class ImageDecoderTest {

    @Test
    void turboJpegDecoderIsRegistered() {
        Set<String> names = ServiceProvider.of(ImageDecoder.class).getExtensions();
        assertTrue(names.contains("TURBOJPEG"), "注册表必须含 TURBOJPEG，实际 " + names);
        assertTrue(names.contains("TJ"), "注册表必须含 TJ 别名，实际 " + names);
        assertTrue(names.contains("LIBJPEG-TURBO"), "注册表必须含 LIBJPEG-TURBO 别名，实际 " + names);

        ImageDecoder decoder = ServiceProvider.of(ImageDecoder.class).getExtension("turbojpeg");
        assertNotNull(decoder);
        assertEquals(TurboJpegImageDecoder.class, decoder.getClass());
        assertEquals(decoder.getClass(), ServiceProvider.of(ImageDecoder.class).getExtension("tj").getClass(),
                "tj 别名必须与 turbojpeg 同实现类");
        assertNull(ServiceProvider.of(ImageDecoder.class).getExtension("no-such-decoder"),
                "未知实现必须返回 null");
    }

    @Test
    void decodeIsExplicitAboutNativeAvailability() throws Exception {
        ImageDecoder decoder = ServiceProvider.of(ImageDecoder.class).getExtension("turbojpeg");
        assertNotNull(decoder);
        BufferedImage image = new BufferedImage(24, 12, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
            if (!ImageIO.write(image, "jpeg", ios)) {
                throw new IllegalStateException("本机 ImageIO 无 JPEG 写入器");
            }
        }
        byte[] jpeg = baos.toByteArray();
        try {
            Dimension dimension = decoder.probeDimension(jpeg);
            assertNotNull(dimension, "有原生库时探测尺寸必须非空");
            assertEquals(24, dimension.width);
            assertEquals(12, dimension.height);
            BufferedImage decoded = decoder.decode(jpeg);
            assertNotNull(decoded, "有原生库时解码结果必须非空");
            assertEquals(24, decoded.getWidth());
            assertEquals(12, decoded.getHeight());
        } catch (RuntimeException e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("libjpeg") || hint.contains("turbojpeg") || hint.contains("native"),
                    "无原生库时失败信息必须可定位，实际 " + hint);
        }
    }
}
