package com.chua.sonnetdb.support.client;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SonnetdbFrame} 编解码门户测试：纯字节契约，不依赖网络与服务端。
 *
 * <p>断言依据 SonnetDB Frame Protocol v1（12 字节信封 + SQL Execute payload）与官方 Java
 * connector 的 {@code SonnetDbFrameCodec} 同形合同。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SonnetdbFrameTest {

    /**
     * 请求帧：信封 + db/sql/参数结构。
     */
    @Test
    void encodesExecuteRequest() {
        String sql = "INSERT INTO t (a) VALUES (?)";
        byte[] frame = SonnetdbFrame.encodeExecute(7L, "metrics", sql, 42L);

        assertEquals(frame.length - SonnetdbFrame.HEADER_SIZE, readUInt32(frame, 0));
        assertEquals(1, frame[4] & 0xff);
        assertEquals(SonnetdbFrame.SQL_SERVICE, frame[5] & 0xff);
        assertEquals(SonnetdbFrame.SQL_EXECUTE_OPERATION, frame[6] & 0xff);
        assertEquals(0, frame[7] & 0xff);
        assertEquals(7L, readUInt32(frame, 8));

        assertEquals(1, frame[12] & 0xff);
        int position = 13;
        int databaseLength = frame[position] & 0xff;
        assertEquals("metrics", new String(frame, position + 1, databaseLength, StandardCharsets.UTF_8));
        position += 1 + databaseLength;
        int sqlLength = frame[position] & 0xff;
        assertEquals(sql, new String(frame, position + 1, sqlLength, StandardCharsets.UTF_8));
        position += 1 + sqlLength;

        assertEquals(1, frame[position] & 0xff);
        position += 1;
        assertEquals(0, frame[position] & 0xff);
        assertEquals(SonnetdbFrame.KIND_INT64, frame[position + 1] & 0xff);
        assertEquals(1, frame[position + 2] & 0xff);
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value |= (frame[position + 3 + i] & 0xffL) << (i * 8);
        }
        assertEquals(42L, value);
    }

    /**
     * 成功响应帧：10 字节 payload + 提交终态。
     */
    @Test
    void decodesCommittedResponse() {
        SonnetdbFrame.Result result = SonnetdbFrame.decode(SonnetdbFrame.encodeResponse(9L, 3L));

        assertFalse(result.error());
        assertEquals(3L, result.recordsAffected());
        assertEquals(9L, result.streamId());
    }

    /**
     * 错误帧：Flags=Response|Error，payload 为 code + message。
     */
    @Test
    void decodesErrorFrame() {
        SonnetdbFrame.Result result = SonnetdbFrame.decode(
                SonnetdbFrame.encodeError(9L, "unsupported_capability", "只读查询请走 REST"));

        assertTrue(result.error());
        assertEquals("unsupported_capability", result.errorCode());
        assertEquals("只读查询请走 REST", result.errorMessage());
    }

    /**
     * 信封校验：截断、service 不符、请求帧（无 Response 位）都判 bad_frame。
     */
    @Test
    void rejectsMalformedEnvelope() {
        byte[] valid = SonnetdbFrame.encodeResponse(1L, 1L);

        SonnetdbException truncated = assertThrows(SonnetdbException.class,
                () -> SonnetdbFrame.decode(Arrays.copyOf(valid, valid.length - 1)));
        assertEquals("bad_frame", truncated.errorCode());

        byte[] wrongService = valid.clone();
        wrongService[5] = 2;
        SonnetdbException service = assertThrows(SonnetdbException.class,
                () -> SonnetdbFrame.decode(wrongService));
        assertEquals("bad_frame", service.errorCode());

        SonnetdbException requestFrame = assertThrows(SonnetdbException.class,
                () -> SonnetdbFrame.decode(SonnetdbFrame.encodeExecute(1L, "m", "SELECT 1")));
        assertEquals("bad_frame", requestFrame.errorCode());
    }

    /**
     * 编码前置校验：参数个数、SQL 长度、参数类型、streamId。
     */
    @Test
    void rejectsInvalidRequestInput() {
        Object[] tooMany = new Object[SonnetdbFrame.MAX_PARAMETER_COUNT + 1];
        Arrays.fill(tooMany, 1L);
        assertThrows(IllegalArgumentException.class,
                () -> SonnetdbFrame.encodeExecute(1L, "m", "SELECT ?", tooMany));

        String huge = "x".repeat(SonnetdbFrame.MAX_SQL_BYTES + 1);
        assertThrows(IllegalArgumentException.class,
                () -> SonnetdbFrame.encodeExecute(1L, "m", huge));

        assertThrows(IllegalArgumentException.class,
                () -> SonnetdbFrame.encodeExecute(1L, "m", "SELECT ?", Instant.now()));

        assertThrows(IllegalArgumentException.class,
                () -> SonnetdbFrame.encodeExecute(0x1_0000_0000L, "m", "SELECT 1"));

        assertThrows(IllegalArgumentException.class,
                () -> SonnetdbFrame.encodeResponse(1L, -1L));
    }

    /**
     * 常见参数类型都按协议 kind 编码（Long/Integer/Float64/Boolean/String/Blob/null）。
     */
    @Test
    void encodesCommonParameterKinds() {
        byte[] frame = SonnetdbFrame.encodeExecute(1L, "m", "INSERT INTO t VALUES (?,?,?,?,?,?)",
                5, 1.5d, true, "x", new byte[]{1, 2}, null);

        int[] database = readVarUInt(frame, SonnetdbFrame.HEADER_SIZE + 1);
        int position = database[1] + database[0];
        int[] sql = readVarUInt(frame, position);
        position = sql[1] + sql[0];
        int[] count = readVarUInt(frame, position);
        assertEquals(6, count[0]);
        position = count[1];

        int[] kinds = new int[6];
        int[] hasValues = new int[6];
        for (int i = 0; i < 6; i++) {
            int[] name = readVarUInt(frame, position);
            position = name[1] + name[0];
            kinds[i] = frame[position++] & 0xff;
            hasValues[i] = frame[position++] & 0xff;
            position = skipValue(frame, position, kinds[i]);
        }
        assertEquals(java.util.List.of(SonnetdbFrame.KIND_INT64, SonnetdbFrame.KIND_FLOAT64,
                SonnetdbFrame.KIND_BOOLEAN, SonnetdbFrame.KIND_STRING,
                SonnetdbFrame.KIND_BLOB, SonnetdbFrame.KIND_NULL),
                java.util.Arrays.stream(kinds).boxed().toList());
        assertEquals(java.util.List.of(1, 1, 1, 1, 1, 0),
                java.util.Arrays.stream(hasValues).boxed().toList());
        assertEquals(frame.length, position);
    }

    /**
     * 读 LEB128 varuint，返回 [值, 新偏移]。
     *
     * @param bytes  字节
     * @param offset 偏移
     * @return [值, 新偏移]
     */
    private static int[] readVarUInt(byte[] bytes, int offset) {
        int value = 0;
        int shift = 0;
        int position = offset;
        while (true) {
            int next = bytes[position++] & 0xff;
            value |= (next & 0x7f) << shift;
            if ((next & 0x80) == 0) {
                return new int[]{value, position};
            }
            shift += 7;
        }
    }

    /**
     * 按 kind 跳过参数值。
     *
     * @param bytes  字节
     * @param offset 偏移
     * @param kind   参数类型码
     * @return 跳过后的偏移
     */
    private static int skipValue(byte[] bytes, int offset, int kind) {
        return switch (kind) {
            case SonnetdbFrame.KIND_INT64, SonnetdbFrame.KIND_FLOAT64 -> offset + 8;
            case SonnetdbFrame.KIND_BOOLEAN -> offset + 1;
            case SonnetdbFrame.KIND_STRING, SonnetdbFrame.KIND_BLOB -> {
                int[] length = readVarUInt(bytes, offset);
                yield length[1] + length[0];
            }
            default -> offset;
        };
    }

    /**
     * 读 u32（little-endian）。
     *
     * @param bytes  字节
     * @param offset 偏移
     * @return 值
     */
    private static long readUInt32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xffL)
                | ((bytes[offset + 1] & 0xffL) << 8)
                | ((bytes[offset + 2] & 0xffL) << 16)
                | ((bytes[offset + 3] & 0xffL) << 24);
    }
}
