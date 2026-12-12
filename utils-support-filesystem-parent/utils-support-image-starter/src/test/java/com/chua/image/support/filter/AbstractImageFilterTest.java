package com.chua.image.support.filter;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AbstractImageFilter} 门户测试：注册目录与负片真实往返。
 *
 * <p>门户入口 = SPI 注册目录核对 + 子类 {@code converter}。注册表含
 * NEGATIVE 等名（探针实测全量枚举非空）；负片实现把每个通道取反：
 * {@code 0x102030 -> 0xEFDFCF}、纯白 -> 纯黑，证明滤镜真实发生。</p>
 */
class AbstractImageFilterTest {

    @Test
    void filtersAreRegistered() {
        Set<String> names = ServiceProvider.of(AbstractImageFilter.class).getExtensions();
        assertTrue(!names.isEmpty(), "注册表不得为空");
        assertTrue(names.contains("NEGATIVE"), "注册表必须含 NEGATIVE，实际 " + names);
        assertTrue(names.contains("GAUSSIANBLUR"), "注册表必须含 GAUSSIANBLUR，实际 " + names);
    }

    @Test
    void negativeInvertsChannels() throws Exception {
        BufferedImage src = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        src.setRGB(0, 0, 0x102030);
        src.setRGB(1, 0, 0xFFFFFF);
        BufferedImage out = new ImageNegativeImageFilter().converter(src);
        assertNotNull(out, "负片结果必须非空");
        assertEquals(2, out.getWidth());
        assertEquals(1, out.getHeight());
        assertEquals(0xEFDFCF, out.getRGB(0, 0) & 0xFFFFFF, "0x102030 取反必须为 0xEFDFCF");
        assertEquals(0x000000, out.getRGB(1, 0) & 0xFFFFFF, "纯白取反必须为纯黑");
    }
}
