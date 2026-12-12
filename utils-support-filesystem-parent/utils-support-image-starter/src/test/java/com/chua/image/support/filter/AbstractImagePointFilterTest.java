package com.chua.image.support.filter;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AbstractImagePointFilter} 门户测试：灰度点滤镜真实往返。
 *
 * <p>门户入口 = SPI 按名取 {@code grayscale} 实现后 {@code converter}。
 * 纯红像素经 NTSC 灰度转换必须得约 76 的灰值（0.299*255）、纯白保持 255，
 * 证明逐像素 {@code filterRgb} 真实发生而不是原图复制。</p>
 */
class AbstractImagePointFilterTest {

    @Test
    void grayscaleIsRegistered() {
        Set<String> names = ServiceProvider.of(AbstractImagePointFilter.class).getExtensions();
        assertTrue(names.contains("GRAYSCALE"), "注册表必须含 GRAYSCALE，实际 " + names);
        Object instance = ServiceProvider.of(AbstractImagePointFilter.class).getExtension("grayscale");
        assertNotNull(instance, "按名 grayscale 必须取到实例");
        assertEquals(ImageGrayscaleFilter.class, instance.getClass());
    }

    @Test
    void grayscaleConvertsRedToNtscGray() throws Exception {
        BufferedImage src = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        src.setRGB(0, 0, 0xFFFF0000);
        src.setRGB(1, 0, 0xFFFFFFFF);
        BufferedImage out = new ImageGrayscaleFilter().converter(src);
        assertNotNull(out, "灰度结果必须非空");
        assertEquals(2, out.getWidth());
        assertEquals(1, out.getHeight());
        int redGray = (out.getRGB(0, 0) >> 16) & 0xFF;
        assertEquals(76, redGray, 2, "纯红 NTSC 灰度必须约 76，实际 " + redGray);
        assertEquals(255, (out.getRGB(1, 0) >> 16) & 0xFF, "纯白灰度必须为 255");
    }
}
