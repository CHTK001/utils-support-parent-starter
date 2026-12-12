package com.chua.zxing.support.qr.background;

import com.chua.common.support.lang.qr.BackgroundSetting;
import com.chua.common.support.lang.qr.QrSetting;
import com.chua.common.support.spi.ServiceProvider;
import com.github.hui.quick.plugin.qrcode.wrapper.BitMatrixEx;
import com.google.zxing.qrcode.encoder.QRCode;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BackgroundResolver} 门户测试：渐进空洞背景合成真实往返。
 *
 * <p>门户入口 = SPI 注册目录核对 + 实现类直接构造（索引为裸类名多别名，
 * 按名 {@code getExtension} 对裸类名登记的口径不保证命中，故注册断言落在
 * 目录枚举上，实例经构造取得——与探针实测口径一致）。
 * 断言：注册表含 PROGRESSIVE/DEFAULT/EMPTINESS 三名、200×200 纯色背景图
 * 合成后尺寸不变、背景图为 {@code null} 时回 {@code null}（契约内降级，
 * 不抛异常冒充已合成）。</p>
 */
class BackgroundResolverTest {

    private static BitMatrixEx matrix() {
        BitMatrixEx matrix = new BitMatrixEx();
        matrix.setWidth(21);
        matrix.setHeight(21);
        return matrix;
    }

    @Test
    void progressiveResolverIsRegistered() {
        Set<String> names = ServiceProvider.of(BackgroundResolver.class).getExtensions();
        assertTrue(names.contains("PROGRESSIVE"), "注册表必须含 PROGRESSIVE，实际 " + names);
        assertTrue(names.contains("EMPTINESS"), "注册表必须含 EMPTINESS，实际 " + names);
        assertTrue(names.contains("DEFAULT"), "注册表必须含 DEFAULT，实际 " + names);
    }

    @Test
    void resolveKeepsBackgroundSize() {
        BackgroundResolver resolver = new ProgressiveEmptinessBackgroundResolver();
        BufferedImage background = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        BufferedImage resolved = resolver.resolve(new QrSetting(), new BackgroundSetting(),
                background, new QRCode(), matrix());
        assertNotNull(resolved, "合成结果必须非空");
        assertEquals(200, resolved.getWidth(), "合成不得改变背景尺寸");
        assertEquals(200, resolved.getHeight());
    }

    @Test
    void resolveWithNullImageReturnsNull() {
        BackgroundResolver resolver = new ProgressiveEmptinessBackgroundResolver();
        assertNull(resolver.resolve(new QrSetting(), new BackgroundSetting(),
                        null, new QRCode(), matrix()),
                "无背景图时必须回 null（契约内降级），不得抛异常或伪造合成图");
    }
}
