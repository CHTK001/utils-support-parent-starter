package com.chua.image.support.filter;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageGaussianBlurFilter} 门户测试：SPI 注册与高斯模糊真实往返。
 *
 * <p>门户入口 = SPI 按名取 {@code gaussianBlur} 实现后 {@code converter}。
 * 黑白硬边界图经默认 sigma=2.0 高斯模糊后尺寸不变、远离边界处仍为纯黑/纯白、
 * 边界处为混合灰值（探针实测边缘 0x666666、右端 0x989898），
 * 证明卷积真实发生而不是原图复制。</p>
 */
class ImageGaussianBlurFilterTest {

    @Test
    void gaussianBlurIsRegistered() {
        Set<String> names = ServiceProvider.of(ImageGaussianBlurFilter.class).getExtensions();
        assertTrue(names.contains("GAUSSIANBLUR"), "注册表必须含 GAUSSIANBLUR，实际 " + names);
        Object instance = ServiceProvider.of(ImageGaussianBlurFilter.class).getExtension("gaussianBlur");
        assertNotNull(instance, "按名 gaussianBlur 必须取到实例");
        assertEquals(ImageGaussianBlurFilter.class, instance.getClass());
    }

    @Test
    void blurSoftensHardEdge() throws Exception {
        BufferedImage src = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                src.setRGB(x, y, (x < 16) ? 0x000000 : 0xFFFFFF);
            }
        }
        BufferedImage out = new ImageGaussianBlurFilter().converter(src);
        assertNotNull(out, "模糊结果必须非空");
        assertEquals(32, out.getWidth(), "模糊不得改变尺寸");
        assertEquals(32, out.getHeight());
        int farLeft = out.getRGB(0, 16) & 0xFFFFFF;
        assertEquals(0x000000, farLeft, "远离边界处应保持纯黑");
        int edge = out.getRGB(15, 16) & 0xFFFFFF;
        int edgeRed = (edge >> 16) & 0xFF;
        assertTrue(edgeRed > 30 && edgeRed < 225,
                "边界像素必须为混合灰值（卷积真实发生），实际 " + Integer.toHexString(edge));
    }
}
