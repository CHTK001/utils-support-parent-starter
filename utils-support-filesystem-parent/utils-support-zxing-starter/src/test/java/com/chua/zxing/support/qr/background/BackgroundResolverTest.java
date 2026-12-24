package com.chua.zxing.support.qr.background;

import com.chua.common.support.lang.qr.BackgroundSetting;
import com.chua.common.support.lang.qr.QrSetting;
import com.chua.common.support.spi.ServiceProvider;
import com.github.hui.quick.plugin.qrcode.wrapper.BitMatrixEx;
import com.google.zxing.qrcode.encoder.QRCode;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link BackgroundResolver} 门户测试：渐进空洞背景合成真实往返。
 *
 * <p>门户入口 = 按 SPI 别名 {@code progressive} 取实现（索引为裸类名多别名，
 * 实际解析经 {@code getExtension}）。
 * 断言：200×200 纯色背景图合成后尺寸不变、背景图为 {@code null} 时回 {@code null}
 * （契约内降级，不抛异常冒充已合成）。</p>
 */
class BackgroundResolverTest {

    private static BitMatrixEx matrix() {
        BitMatrixEx matrix = new BitMatrixEx();
        matrix.setWidth(21);
        matrix.setHeight(21);
        return matrix;
    }

    private static BackgroundResolver resolver() {
        BackgroundResolver resolver = ServiceProvider.of(BackgroundResolver.class).getExtension("progressive");
        assertNotNull(resolver, "progressive 背景解析器必须可按 SPI 别名取用");
        return resolver;
    }

    @Test
    void resolveKeepsBackgroundSize() {
        BackgroundResolver resolver = resolver();
        BufferedImage background = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        BufferedImage resolved = resolver.resolve(new QrSetting(), new BackgroundSetting(),
                background, new QRCode(), matrix());
        assertNotNull(resolved, "合成结果必须非空");
        assertEquals(200, resolved.getWidth(), "合成不得改变背景尺寸");
        assertEquals(200, resolved.getHeight());
    }

    @Test
    void resolveWithNullImageReturnsNull() {
        BackgroundResolver resolver = resolver();
        assertNull(resolver.resolve(new QrSetting(), new BackgroundSetting(),
                        null, new QRCode(), matrix()),
                "无背景图时必须回 null（契约内降级），不得抛异常或伪造合成图");
    }
}
