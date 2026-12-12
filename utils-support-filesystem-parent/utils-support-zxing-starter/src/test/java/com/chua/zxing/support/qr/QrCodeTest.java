package com.chua.zxing.support.qr;

import com.chua.common.support.lang.qr.AbstractQrCode;
import com.chua.common.support.lang.qr.CodeEyeSetting;
import com.chua.common.support.lang.qr.CodeEyeStyle;
import com.chua.common.support.lang.qr.CodeLevel;
import com.chua.common.support.lang.qr.CodePointSetting;
import com.chua.common.support.lang.qr.CodePointStyle;
import com.chua.common.support.lang.qr.QrSetting;
import com.chua.common.support.spi.ServiceProvider;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.Result;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AbstractQrCode} 门户测试：default 实现对真实内容的生成与回读。
 *
 * <p>门户入口 = SPI 带参取实现 {@code getNewExtension("default", QrSetting)}
 * （实现须配置构造，无参取命中不了是设计口径）后 {@code out(content, stream)}。
 * 断言落在业务结论上：注册表、带参取到 DefaultQrCode、无参取为空、
 * 生成的 PNG 可被 ZXing 回读出原文、空配置子对象显式拒绝。</p>
 *
 * <p>注：定位点样式须给有注册渲染器的取值（如 CIRCLE）；NONE 无对应渲染器
 * 会在绘制时 NPE，那是配置误用而非生成能力缺口。</p>
 */
class QrCodeTest {

    private static QrSetting setting() {
        QrSetting setting = new QrSetting();
        setting.setWidth(300);
        setting.setHeight(300);
        setting.setCodeLevel(CodeLevel.M);
        CodePointSetting point = new CodePointSetting();
        point.setCodePoint(CodePointStyle.RECTANGLE);
        point.setCodePointColor("#000000");
        setting.setCodePointSetting(point);
        CodeEyeSetting eye = new CodeEyeSetting();
        eye.setCodeEye(CodeEyeStyle.CIRCLE);
        eye.setCodeEyeColor("#000000");
        setting.setCodeEyeSetting(eye);
        return setting;
    }

    @Test
    void defaultQrCodeIsRegistered() {
        Set<String> names = ServiceProvider.of(AbstractQrCode.class).getExtensions();
        assertTrue(names.contains("DEFAULT"), "注册表必须含 DEFAULT，实际 " + names);
        assertTrue(names.contains("ZXING"), "注册表必须含 ZXING，实际 " + names);
        AbstractQrCode qr = ServiceProvider.of(AbstractQrCode.class).getNewExtension("default", setting());
        assertNotNull(qr);
        assertEquals(DefaultQrCode.class, qr.getClass());
        assertNull(ServiceProvider.of(AbstractQrCode.class).getExtension("default"),
                "须构造参数的实现无参取必须为空（带参口径），不得静默造无配置实例");
    }

    @Test
    void generatedPngDecodesBackToOriginalText() throws Exception {
        AbstractQrCode qr = ServiceProvider.of(AbstractQrCode.class).getNewExtension("default", setting());
        assertNotNull(qr);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        qr.out("https://example.com/portal-test", out);
        byte[] png = out.toByteArray();
        assertTrue(png.length > 100, "生成的 PNG 必须有实质字节，实际 " + png.length);
        assertEquals(0x89, png[0] & 0xff, "必须是 PNG 签名首字节");
        assertEquals('P', png[1] & 0xff, "必须是 PNG 签名第二字节");
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(image, "生成的字节必须可被 ImageIO 解码为图片");
        Result decoded = new QRCodeReader().decode(
                new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image))));
        assertEquals("https://example.com/portal-test", decoded.getText(),
                "ZXing 回读必须还原原文（生成链真实闭环）");
    }

    @Test
    void nullSettingIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AbstractQrCode(null) {
            @Override
            public void out(String content, OutputStream outputStream) {
            }
        }, "QrSetting 为 null 必须在构造期拒绝");
    }
}
