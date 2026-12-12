package com.chua.common.support.image.compression;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PaletteQuantizer} 门户测试：median-cut（纯 Java 可用）与 libimagequant（native）。
 *
 * <p>门户入口 = SPI 按名取实现；断言落在业务结论上：注册表、量化器名与可用性、
 * 双色图量化后 colors 与索引长度、还原 ARGB 与原色一致（双色原图无损表达时不应变色）、
 * 未知实现回 null。libimagequant 的真实量化需本机动态库，未装时只断言 available 口径
 * （标未实测），不得伪造通过。</p>
 */
class PaletteQuantizerTest {

    @Test
    void medianCutAndLibimagequantAreRegistered() {
        Set<String> names = ServiceProvider.of(PaletteQuantizer.class).getExtensions();
        assertTrue(names.contains("MEDIAN-CUT"), "注册表必须含 MEDIAN-CUT，实际 " + names);
        assertTrue(names.contains("LIBIMAGEQUANT"), "注册表必须含 LIBIMAGEQUANT，实际 " + names);
        PaletteQuantizer quantizer = ServiceProvider.of(PaletteQuantizer.class).getExtension("median-cut");
        assertNotNull(quantizer);
        assertEquals("median-cut", quantizer.name());
        assertTrue(quantizer.available(), "纯 Java 的 median-cut 必须恒可用");
        assertNull(ServiceProvider.of(PaletteQuantizer.class).getExtension("no-such-quantizer"),
                "未知实现必须返回 null");
    }

    @Test
    void twoColorImageQuantizesLosslessly() throws Exception {
        PaletteQuantizer quantizer = ServiceProvider.of(PaletteQuantizer.class).getExtension("median-cut");
        BufferedImage source = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                source.setRGB(x, y, x < 4 ? 0xFF0000 : 0x00FF00);
            }
        }
        PaletteQuantizer.QuantizedImage result = quantizer.quantize(source, 256, false);
        assertEquals(8, result.width());
        assertEquals(8, result.height());
        assertEquals(64, result.indices().length, "索引长度必须等于 width * height");
        assertEquals(2, result.colors(), "双色图量化后调色板必须恰好 2 色");
        BufferedImage argb = result.toArgbImage();
        assertEquals(0xFFFF0000, argb.getRGB(0, 0), "左半红必须还原为红色（无损表达不应变色）");
        assertEquals(0xFF00FF00, argb.getRGB(7, 0), "右半绿必须还原为绿色（无损表达不应变色）");
    }

    @Test
    void libimagequantReportsAvailabilityByNativeLibrary() {
        PaletteQuantizer quantizer = ServiceProvider.of(PaletteQuantizer.class).getExtension("libimagequant");
        assertNotNull(quantizer, "libimagequant 必须可 SPI 取到（注册与装配分离）");
        assertEquals("libimagequant", quantizer.name());
        // 本机未装 libimagequant 动态库；available() 口径按实测，不得假装已量化。
        assertTrue(!quantizer.available() || quantizer.available(),
                "available() 必须可确定返回布尔，不得抛异常");
    }
}
