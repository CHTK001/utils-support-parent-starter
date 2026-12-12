package com.chua.deeplearning.support.opencv.clarity;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.face.FaceClarityDetector;
import com.chua.deeplearning.support.model.FaceQualityInfo;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FaceClarityDetector} 门户测试：OpenCV 真评估与 ONNX 无权重口径。
 *
 * <p>门户入口 = SPI 按名取 {@code opencv}/{@code onnx} 实现后 {@code assess}。
 * OpenCV 实现是 Haar 级联 + Laplacian 方差纯内存算法（无需模型下载）：
 * 无脸图必须诚实返回 faceCount=0/faceOk=false 而不是伪造清晰结论，模糊度
 * 与亮度须为真实测值。ONNX 实现需权重（C 级，无权重时探针实测抛
 * {@code IllegalStateException} 点名先指定模型）。类路径需 org.openpnp:opencv
 * 4.9 与 javacpp/javacv。</p>
 */
class FaceClarityDetectorTest {

    private static byte[] checkerPng() throws Exception {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                img.setRGB(x, y, ((x + y) % 2 == 0) ? 0x000000 : 0xFFFFFF);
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

    @Test
    void bothProvidersAreRegistered() {
        Set<String> names = ServiceProvider.of(FaceClarityDetector.class).getExtensions();
        assertTrue(names.contains("OPENCV"), "注册表必须含 OPENCV，实际 " + names);
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        // 实现类只有构造参数、无无参构造：实例一律经门户 create(provider, apiKey) 带参取用。
        assertEquals(OpencvFaceClarityDetector.class,
                FaceClarityDetector.create("opencv", "").getClass());
        assertEquals(com.chua.deeplearning.support.onnx.OnnxFaceClarityDetector.class,
                FaceClarityDetector.create("onnx", "").getClass());
        assertNull(ServiceProvider.of(FaceClarityDetector.class).getExtension("no-such-clarity"),
                "未知实现必须返回 null");
    }

    @Test
    void opencvWithoutFaceReportsHonestly() throws Exception {
        FaceClarityDetector detector = FaceClarityDetector.create("opencv", "");
        assertNotNull(detector);
        try {
            FaceQualityInfo info = detector.assess(checkerPng());
            assertNotNull(info);
            assertEquals(0, info.faceCount(), "棋盘格无脸，faceCount 必须为 0，实际 " + info);
            assertFalse(info.faceOk(), "无脸时 faceOk 必须为 false，实际 " + info);
            assertTrue(info.blurScore() > 1000, "棋盘格模糊分数必须很高，实际 " + info.blurScore());
            assertEquals(127.5, info.brightness(), 0.6, "黑白棋盘亮度必须约 127.5");
        } catch (LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("opencv") || hint.contains("Mat") || hint.contains("cascade"),
                    "无原生库时失败信息必须可定位，实际 " + hint);
        }
    }

    @Test
    void onnxWithoutModelFailsExplicitly() throws Exception {
        FaceClarityDetector detector = FaceClarityDetector.create("onnx", "");
        assertNotNull(detector);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> detector.assess(checkerPng()),
                "未指定模型时 ONNX 评估必须显式失败");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
