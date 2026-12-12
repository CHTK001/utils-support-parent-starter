package com.chua.common.support.ai.image;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AiImageDetector} 门户测试：默认实现取用、按名回落、可用性与判定降级。
 *
 * <p>只测门户契约（{@code create/create(String)/available/detect}）：
 * 默认必须是启发式、未注册名回落默认、坏数据不抛异常只给 UNKNOWN、
 * 启发式不产出概率（{@code aiProbability == null} 而非 0）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class AiImageDetectorPortalTest {

    /**
     * 默认取用必须是启发式且永远可用（模型实现不得顶掉默认）。
     */
    @Test
    void defaultIsHeuristicAndAvailable() {
        AiImageDetector detector = AiImageDetector.create();
        assertNotNull(detector, "默认实现永不为 null");
        assertEquals(AiImageDetector.DEFAULT_NAME, detector.name(),
                "默认实现必须是 " + AiImageDetector.DEFAULT_NAME);
        assertTrue(detector.available(), "默认启发式必须可用");
    }

    /**
     * 按名取用：空名 / 空白 / 未注册名一律回落默认实现，如实反映在 name() 上。
     */
    @Test
    void namedLookupFallsBackToDefault() {
        assertEquals(AiImageDetector.DEFAULT_NAME, AiImageDetector.create(null).name());
        assertEquals(AiImageDetector.DEFAULT_NAME, AiImageDetector.create("").name());
        assertEquals(AiImageDetector.DEFAULT_NAME, AiImageDetector.create("  ").name());
        assertEquals(AiImageDetector.DEFAULT_NAME, AiImageDetector.create("no-such-detector").name());
        assertEquals(AiImageDetector.DEFAULT_NAME,
                AiImageDetector.create(AiImageDetector.DEFAULT_NAME).name());
    }

    /**
     * 坏数据不抛异常：空 / 过短 / 非图片字节 -> UNKNOWN 结论（不是「人工创作」）。
     */
    @Test
    void badDataYieldsUnknownNotHuman() {
        AiImageDetector detector = AiImageDetector.create();
        for (byte[] bad : new byte[][]{null, new byte[0], new byte[]{1, 2, 3},
                "not an image at all".getBytes(java.nio.charset.StandardCharsets.UTF_8)}) {
            AiImageDetectResult result = detector.detect(bad);
            assertNotNull(result, "判定永不为 null");
            assertEquals(AiImageVerdict.UNKNOWN, result.verdict(),
                    "无法解码必须 UNKNOWN，不能冒充 NO_AI_SIGNAL（人工）");
            assertFalse(result.aiGenerated(), "UNKNOWN 不得算 AI 参与");
            assertNull(result.aiProbability(), "启发式不产出概率（null 而非 0）");
            assertEquals(AiImageDetector.DEFAULT_NAME, result.detector(),
                    "detector 必须如实是实际执行者");
        }
    }

    /**
     * 正常（非图片）输入经像素统计后落 NO_AI_SIGNAL（PNG 头 + 纯色像素不命中伪迹）。
     */
    @Test
    void plainImageIsNoAiSignal() throws Exception {
        // 构造一张 2x2 纯色 PNG（签名 + IHDR + IDAT + IEND），像素统计不应命中上采样伪迹
        byte[] png = buildSolidPng();
        AiImageDetectResult result = AiImageDetector.create().detect(png);
        assertNotNull(result);
        assertEquals(AiImageVerdict.NO_AI_SIGNAL, result.verdict(),
                "纯色 PNG 不应被判 AI 参与，实际=" + result.verdict() + " evidence=" + result.evidence());
        assertEquals("PNG", result.format());
        assertFalse(result.aiGenerated());
        assertNull(result.aiProbability());
    }

    /**
     * unavailable 结论与「没发现痕迹」可区分（模型未就绪时的降级形态，门户契约锁定）。
     */
    @Test
    void unavailableIsDistinguishableFromNoSignal() {
        AiImageDetectResult result = AiImageDetectResult.unavailable("onnx", "模型文件缺失");
        assertEquals(AiImageVerdict.UNKNOWN, result.verdict());
        assertEquals(AiImageConfidence.LOW, result.confidence());
        assertEquals("onnx", result.detector());
        assertFalse(result.evidence().isEmpty(), "不可用原因必须进 evidence");
        assertTrue(result.evidence().stream().anyMatch(e -> e != null && e.contains("模型")),
                "evidence 应含不可用原因: " + result.evidence());
        assertFalse(result.aiGenerated());
    }

    /**
     * 构造 2x2 纯色 PNG 字节（最小合法 PNG）。
     *
     * @return PNG 字节
     * @throws Exception zip 异常（不应发生）
     */
    private static byte[] buildSolidPng() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        // IHDR 2x2, 8-bit truecolor
        byte[] ihdr = new byte[13];
        ihdr[0] = 0; ihdr[1] = 0; ihdr[2] = 0; ihdr[3] = 2;   // width 2
        ihdr[4] = 0; ihdr[5] = 0; ihdr[6] = 0; ihdr[7] = 2;   // height 2
        ihdr[8] = 8; ihdr[9] = 2;                              // bit depth, color type RGB
        ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
        pngChunk(out, "IHDR", ihdr);
        // IDAT: 每行 filter 0 + 2 像素 * RGB(255,255,255)
        java.util.zip.Deflater deflater = new java.util.zip.Deflater();
        byte[] raw = new byte[2 * (1 + 2 * 3)];
        for (int row = 0; row < 2; row++) {
            raw[row * 7] = 0;
            for (int i = 0; i < 6; i++) {
                raw[row * 7 + 1 + i] = (byte) 0xFF;
            }
        }
        deflater.setInput(raw);
        deflater.finish();
        byte[] compressed = new byte[64];
        int n = deflater.deflate(compressed);
        deflater.end();
        pngChunk(out, "IDAT", java.util.Arrays.copyOf(compressed, n));
        pngChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    /**
     * 写 PNG chunk（长度 + 类型 + 数据 + CRC）。
     *
     * @param out  输出
     * @param type chunk 类型
     * @param data 数据
     */
    private static void pngChunk(java.io.ByteArrayOutputStream out, String type, byte[] data) {
        writeInt(out, data.length);
        byte[] typeBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        out.write(typeBytes, 0, typeBytes.length);
        out.write(data, 0, data.length);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(typeBytes);
        crc.update(data);
        writeInt(out, (int) crc.getValue());
    }

    /**
     * 写大端 int。
     *
     * @param out   输出
     * @param value 值
     */
    private static void writeInt(java.io.ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }
}