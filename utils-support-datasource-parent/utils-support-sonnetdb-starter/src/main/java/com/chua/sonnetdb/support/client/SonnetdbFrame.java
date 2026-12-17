package com.chua.sonnetdb.support.client;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * SonnetDB 二进制帧（Frame Protocol v1）编解码：SQL Execute（service=3, op=2）。
 *
 * <p>与官方 Java connector 的 {@code SonnetDbFrameCodec} 同一契约，但只保留本模块用得到的
 * SQL Execute 切片，且不依赖任何 native 库（官方 connector 是嵌入式 JNI/FFM 通道）。</p>
 *
 * <h2>信封（固定 12 字节，little-endian）</h2>
 * <pre>
 * 偏移 0  u32 payloadLength
 * 偏移 4  u8  version          = 1
 * 偏移 5  u8  service          = 3（SQL）
 * 偏移 6  u8  op               = 2（Execute）
 * 偏移 7  u8  flags            = 0 请求 / 1 Response / 3 Response|Error
 * 偏移 8  u32 streamId         请求选定、响应原样回显
 * </pre>
 *
 * <h2>请求体</h2>
 * <pre>
 * u8 executeVersion=1
 * varstr database
 * varstr sql
 * varuint parameterCount
 * 每个参数：varstr name（位置参数为空串）、u8 kind、u8 hasValue、可选值
 * </pre>
 *
 * <h2>响应体</h2>
 * <ul>
 *   <li>成功（10 字节）：u8 executeVersion=1、i64 recordsAffected、u8 outcome=1（已提交）；</li>
 *   <li>错误（Flags=3）：varstr code、varstr message，HTTP 状态仍是 200。</li>
 * </ul>
 *
 * <p>服务端对该 op 只接受关系表写入与 DDL（{@code CREATE/DROP/INSERT/UPDATE/DELETE}，无
 * {@code RETURNING}）；只读查询需走 REST NDJSON（{@code SonnetdbClient#sql}），否则服务端回
 * {@code unsupported_capability} 错误帧。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SonnetdbFrame {

    /**
     * 帧端点媒体类型
     */
    public static final String CONTENT_TYPE = "application/x-sonnetdb-frame";

    /**
     * 信封版本
     */
    public static final int FRAME_VERSION = 1;

    /**
     * SQL service 编号
     */
    public static final int SQL_SERVICE = 3;

    /**
     * SQL Execute opcode
     */
    public static final int SQL_EXECUTE_OPERATION = 2;

    /**
     * Response 标志位
     */
    public static final int FLAG_RESPONSE = 1;

    /**
     * Error 标志位（隐含 Response）
     */
    public static final int FLAG_ERROR = 2;

    /**
     * 帧头长度
     */
    public static final int HEADER_SIZE = 12;

    /**
     * 单帧 payload 上限（4 MiB）
     */
    public static final int MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;

    /**
     * 参数个数上限
     */
    public static final int MAX_PARAMETER_COUNT = 256;

    /**
     * SQL 文本上限（1 MiB）
     */
    public static final int MAX_SQL_BYTES = 1024 * 1024;

    /**
     * 名字（库/参数）上限
     */
    public static final int MAX_NAME_BYTES = 512;

    /**
     * 参数类型码：NULL
     */
    public static final int KIND_NULL = 0;

    /**
     * 参数类型码：Int64
     */
    public static final int KIND_INT64 = 1;

    /**
     * 参数类型码：Float64
     */
    public static final int KIND_FLOAT64 = 2;

    /**
     * 参数类型码：Boolean
     */
    public static final int KIND_BOOLEAN = 3;

    /**
     * 参数类型码：String
     */
    public static final int KIND_STRING = 4;

    /**
     * 参数类型码：Blob
     */
    public static final int KIND_BLOB = 5;

    /**
     * Execute 请求/响应 payload 版本
     */
    private static final int EXECUTE_VERSION = 1;

    /**
     * 已提交终态标记
     */
    private static final int COMMITTED_OUTCOME = 1;

    /**
     * 成功响应 payload 长度
     */
    private static final int RESPONSE_PAYLOAD_LENGTH = 10;

    /**
     * 工具类，禁止实例化
     */
    private SonnetdbFrame() {
    }

    /**
     * 一帧响应的解码结果。
     *
     * @param error           是否错误帧
     * @param recordsAffected 影响行数（成功帧；错误帧为 -1）
     * @param errorCode       错误码（成功帧为 null）
     * @param errorMessage    错误说明（成功帧为 null）
     * @param streamId        回显的 streamId
     */
    public record Result(
            boolean error,
            long recordsAffected,
            String errorCode,
            String errorMessage,
            long streamId
    ) {

        /**
         * 成功结果。
         *
         * @param recordsAffected 影响行数
         * @param streamId        streamId
         * @return 结果
         */
        public static Result ok(long recordsAffected, long streamId) {
            return new Result(false, recordsAffected, null, null, streamId);
        }

        /**
         * 错误结果。
         *
         * @param code    错误码
         * @param message 错误说明
         * @param streamId streamId
         * @return 结果
         */
        public static Result failed(String code, String message, long streamId) {
            return new Result(true, -1, code, message, streamId);
        }
    }

    /**
     * 编码 SQL Execute 请求帧。
     *
     * <p>参数只支持位置参数（{@code ?}），类型按 Java 类型推断：
     * {@code Long/Integer/Short/Byte → Int64}、{@code Double/Float → Float64}、
     * {@code Boolean}、{@code String}、{@code byte[] → Blob}，{@code null → NULL}。
     * 其它类型（时间、Decimal、向量等精确类型）不支持——需要时改走 REST 字面量内联。</p>
     *
     * @param streamId 关联 id（unsigned 32 位）
     * @param database 数据库名
     * @param sql      SQL 文本
     * @param params   位置参数
     * @return 完整帧字节
     * @throws IllegalArgumentException 参数类型不支持或超出协议上限
     */
    public static byte[] encodeExecute(long streamId, String database, String sql, Object... params) {
        validateStreamId(streamId);
        byte[] databaseBytes = utf8(database, MAX_NAME_BYTES, "database");
        if (databaseBytes.length == 0) {
            throw new IllegalArgumentException("database 不能为空");
        }
        byte[] sqlBytes = utf8(sql, MAX_SQL_BYTES, "sql");
        if (sqlBytes.length == 0) {
            throw new IllegalArgumentException("sql 不能为空");
        }
        List<Object> values = params == null ? List.of() : java.util.Arrays.asList(params);
        if (values.size() > MAX_PARAMETER_COUNT) {
            throw new IllegalArgumentException("参数个数超过协议上限 " + MAX_PARAMETER_COUNT);
        }
        ByteArrayOutputStream payload = new ByteArrayOutputStream(64 + sqlBytes.length + values.size() * 16);
        payload.write(EXECUTE_VERSION);
        writeVarString(payload, databaseBytes);
        writeVarString(payload, sqlBytes);
        writeVarUInt(payload, values.size());
        for (Object value : values) {
            // 位置参数：name 为空串
            writeVarString(payload, new byte[0]);
            writeParameter(payload, value);
        }
        if (payload.size() > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("SQL Execute payload 超过协议上限 4 MiB");
        }
        return frame(payload.toByteArray(), 0, streamId);
    }

    /**
     * 编码一条成功的 SQL Execute 响应帧（供服务端桩 / 测试使用）。
     *
     * @param streamId        回显的 streamId
     * @param recordsAffected 影响行数（非负）
     * @return 完整帧字节
     */
    public static byte[] encodeResponse(long streamId, long recordsAffected) {
        validateStreamId(streamId);
        if (recordsAffected < 0) {
            throw new IllegalArgumentException("recordsAffected 必须非负: " + recordsAffected);
        }
        ByteArrayOutputStream payload = new ByteArrayOutputStream(RESPONSE_PAYLOAD_LENGTH);
        payload.write(EXECUTE_VERSION);
        writeLong(payload, recordsAffected);
        payload.write(COMMITTED_OUTCOME);
        return frame(payload.toByteArray(), FLAG_RESPONSE, streamId);
    }

    /**
     * 编码一条错误帧（Flags=Response|Error，payload 为 varstr code + varstr message）。
     *
     * @param streamId 回显的 streamId
     * @param code     错误码
     * @param message  错误说明
     * @return 完整帧字节
     */
    public static byte[] encodeError(long streamId, String code, String message) {
        validateStreamId(streamId);
        ByteArrayOutputStream payload = new ByteArrayOutputStream(32);
        writeVarString(payload, utf8(code, MAX_NAME_BYTES, "error code"));
        writeVarString(payload, utf8(message, MAX_PAYLOAD_BYTES, "error message"));
        return frame(payload.toByteArray(), FLAG_RESPONSE | FLAG_ERROR, streamId);
    }

    /**
     * 解码一帧响应（成功帧或错误帧）。
     *
     * @param frame 完整帧字节（单帧）
     * @return 解码结果
     * @throws SonnetdbException 帧结构非法（错误码 {@code bad_frame}）
     */
    public static Result decode(byte[] frame) {
        if (frame == null || frame.length < HEADER_SIZE) {
            throw badFrame("帧长度小于帧头");
        }
        long payloadLength = readUInt32(frame, 0);
        if (payloadLength > MAX_PAYLOAD_BYTES || payloadLength != frame.length - HEADER_SIZE) {
            throw badFrame("帧 payload 长度与帧头不一致");
        }
        if ((frame[4] & 0xff) != FRAME_VERSION) {
            throw badFrame("不支持的帧版本: " + (frame[4] & 0xff));
        }
        if ((frame[5] & 0xff) != SQL_SERVICE) {
            throw badFrame("帧 service 不是 SQL: " + (frame[5] & 0xff));
        }
        if ((frame[6] & 0xff) != SQL_EXECUTE_OPERATION) {
            throw badFrame("帧 op 不是 Execute: " + (frame[6] & 0xff));
        }
        int flags = frame[7] & 0xff;
        if ((flags & FLAG_RESPONSE) == 0 || (flags & 0xFC) != 0) {
            throw badFrame("响应帧 flags 非法: " + flags);
        }
        long streamId = readUInt32(frame, 8);
        byte[] payload = new byte[(int) payloadLength];
        System.arraycopy(frame, HEADER_SIZE, payload, 0, payload.length);
        Reader reader = new Reader(payload);
        if ((flags & FLAG_ERROR) != 0) {
            String code = reader.readVarString("error code");
            String message = reader.readVarString("error message");
            if (reader.remaining() != 0) {
                throw badFrame("错误帧尾部存在多余字节");
            }
            return Result.failed(code, message, streamId);
        }
        if (payload.length != RESPONSE_PAYLOAD_LENGTH) {
            throw badFrame("成功响应 payload 长度不是 " + RESPONSE_PAYLOAD_LENGTH + ": " + payload.length);
        }
        if (reader.readByte() != EXECUTE_VERSION) {
            throw badFrame("不支持的 Execute 响应版本");
        }
        long recordsAffected = reader.readLong();
        if (recordsAffected < 0 || reader.readByte() != COMMITTED_OUTCOME || reader.remaining() != 0) {
            throw badFrame("Execute 响应不是已提交终态");
        }
        return Result.ok(recordsAffected, streamId);
    }

    // ==================== 编码 ====================

    /**
     * 写一个位置参数（name 已写为空的调用方负责顺序）。
     *
     * @param out   输出
     * @param value 参数值
     */
    private static void writeParameter(ByteArrayOutputStream out, Object value) {
        if (value == null) {
            out.write(KIND_NULL);
            out.write(0);
            return;
        }
        if (value instanceof Long || value instanceof Integer
                || value instanceof Short || value instanceof Byte) {
            out.write(KIND_INT64);
            out.write(1);
            writeLong(out, ((Number) value).longValue());
            return;
        }
        if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            if (!Double.isFinite(number)) {
                throw new IllegalArgumentException("Float64 参数必须是有限浮点数: " + number);
            }
            out.write(KIND_FLOAT64);
            out.write(1);
            writeLong(out, Double.doubleToRawLongBits(number));
            return;
        }
        if (value instanceof Boolean bool) {
            out.write(KIND_BOOLEAN);
            out.write(1);
            out.write(bool ? 1 : 0);
            return;
        }
        if (value instanceof String text) {
            byte[] bytes = utf8(text, MAX_PAYLOAD_BYTES, "string parameter");
            out.write(KIND_STRING);
            out.write(1);
            writeVarString(out, bytes);
            return;
        }
        if (value instanceof byte[] blob) {
            out.write(KIND_BLOB);
            out.write(1);
            writeVarUInt(out, blob.length);
            out.write(blob, 0, blob.length);
            return;
        }
        throw new IllegalArgumentException("Frame 参数只支持 Long/Float/Double/Boolean/String/byte[]，实际为: "
                + value.getClass().getName() + "；其它类型请改走 REST 字面量内联");
    }

    /**
     * 组装信封。
     *
     * @param payload  帧体
     * @param flags    标志位（请求为 0）
     * @param streamId 关联 id
     * @return 完整帧
     */
    private static byte[] frame(byte[] payload, int flags, long streamId) {
        byte[] result = new byte[HEADER_SIZE + payload.length];
        writeUInt32(result, 0, payload.length);
        result[4] = (byte) FRAME_VERSION;
        result[5] = (byte) SQL_SERVICE;
        result[6] = (byte) SQL_EXECUTE_OPERATION;
        result[7] = (byte) flags;
        writeUInt32(result, 8, streamId);
        System.arraycopy(payload, 0, result, HEADER_SIZE, payload.length);
        return result;
    }

    /**
     * 校验 streamId 落在 unsigned 32 位内。
     *
     * @param streamId 关联 id
     */
    private static void validateStreamId(long streamId) {
        if (streamId < 0 || streamId > 0xFFFFFFFFL) {
            throw new IllegalArgumentException("streamId 必须是 unsigned 32 位整数: " + streamId);
        }
    }

    /**
     * 写 u32（little-endian）。
     *
     * @param target 目标数组
     * @param offset 偏移
     * @param value  值
     */
    private static void writeUInt32(byte[] target, int offset, long value) {
        target[offset] = (byte) value;
        target[offset + 1] = (byte) (value >>> 8);
        target[offset + 2] = (byte) (value >>> 16);
        target[offset + 3] = (byte) (value >>> 24);
    }

    /**
     * 写 i64（little-endian）。
     *
     * @param out   输出
     * @param value 值
     */
    private static void writeLong(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 8; i++) {
            out.write((int) (value >>> (i * 8)) & 0xff);
        }
    }

    /**
     * 写 LEB128 varuint。
     *
     * @param out   输出
     * @param value 非负值
     */
    private static void writeVarUInt(ByteArrayOutputStream out, long value) {
        long remaining = value;
        do {
            int next = (int) (remaining & 0x7f);
            remaining >>>= 7;
            out.write(remaining == 0 ? next : next | 0x80);
        } while (remaining != 0);
    }

    /**
     * 写 varstr（varuint 长度 + 原始 UTF-8 字节）。
     *
     * @param out   输出
     * @param bytes UTF-8 字节
     */
    private static void writeVarString(ByteArrayOutputStream out, byte[] bytes) {
        writeVarUInt(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    /**
     * 字符串转 UTF-8 并校验上限。
     *
     * @param text 原文
     * @param limit 字节上限
     * @param label 参数用途
     * @return UTF-8 字节
     */
    private static byte[] utf8(String text, int limit, String label) {
        if (text == null) {
            throw new IllegalArgumentException(label + " 不能为 null");
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limit) {
            throw new IllegalArgumentException(label + " 超过 " + limit + " 字节上限: " + bytes.length);
        }
        return bytes;
    }

    /**
     * 构造 bad_frame 异常。
     *
     * @param message 说明
     * @return 异常
     */
    private static SonnetdbException badFrame(String message) {
        return new SonnetdbException(200, "bad_frame", "SonnetDB 帧结构非法: " + message);
    }

    /**
     * 读 u32（little-endian）。
     *
     * @param source 源数组
     * @param offset 偏移
     * @return 无符号值
     */
    private static long readUInt32(byte[] source, int offset) {
        return (source[offset] & 0xffL)
                | ((source[offset + 1] & 0xffL) << 8)
                | ((source[offset + 2] & 0xffL) << 16)
                | ((source[offset + 3] & 0xffL) << 24);
    }

    /**
     * 帧体顺序读取器（越界即 bad_frame）。
     */
    private static final class Reader {

        /**
         * 帧体
         */
        private final byte[] payload;

        /**
         * 当前偏移
         */
        private int position;

        /**
         * 构造读取器。
         *
         * @param payload 帧体
         */
        private Reader(byte[] payload) {
            this.payload = payload;
        }

        /**
         * 剩余字节数。
         *
         * @return 剩余
         */
        private int remaining() {
            return payload.length - position;
        }

        /**
         * 读 u8。
         *
         * @return 值
         */
        private int readByte() {
            require(1);
            return payload[position++] & 0xff;
        }

        /**
         * 读 i64 little-endian。
         *
         * @return 值
         */
        private long readLong() {
            require(8);
            long value = 0;
            for (int i = 0; i < 8; i++) {
                value |= (payload[position + i] & 0xffL) << (i * 8);
            }
            position += 8;
            return value;
        }

        /**
         * 读 LEB128 varuint。
         *
         * @return 非负值
         */
        private long readVarUInt() {
            long result = 0;
            int shift = 0;
            while (true) {
                int next = readByte();
                result |= (long) (next & 0x7f) << shift;
                if ((next & 0x80) == 0) {
                    return result;
                }
                shift += 7;
                if (shift > 63) {
                    throw badFrame("varuint 超出 64 位");
                }
            }
        }

        /**
         * 读 varstr。
         *
         * @param label 用途
         * @return UTF-8 文本
         */
        private String readVarString(String label) {
            long length = readVarUInt();
            if (length < 0 || length > remaining()) {
                throw badFrame(label + " 长度越界: " + length);
            }
            byte[] bytes = new byte[(int) length];
            System.arraycopy(payload, position, bytes, 0, bytes.length);
            position += bytes.length;
            return new String(bytes, StandardCharsets.UTF_8);
        }

        /**
         * 断言剩余字节足够。
         *
         * @param needed 需要字节数
         */
        private void require(int needed) {
            if (remaining() < needed) {
                throw badFrame("payload 被截断");
            }
        }
    }
}
