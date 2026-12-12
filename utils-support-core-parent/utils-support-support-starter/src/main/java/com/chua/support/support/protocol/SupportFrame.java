package com.chua.support.support.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 分发协议帧：一次拉取往返的完整报文（明文层，传输加密由 TcpServer/TcpClient 的 keylog 流承担）。
 *
 * <h2>帧格式（大端）</h2>
 * <pre>
 * 请求帧:
 *   byte  op            操作码：1=拉取清单 2=拉取分片
 *   long  knownVersion  客户端当前版本（拉取清单时用于 NOT_CHANGED 短路）
 *   utf   objectId
 *   int   index         分片序号（拉取清单时为 -1）
 *
 * 响应帧:
 *   byte  status        0=OK 1=NOT_CHANGED 2=NOT_FOUND 3=UNAUTHORIZED 4=ERROR
 *   utf   message       诊断信息（错误原因为准，永不为空回包）
 *   清单段（status=OK 且含清单时）:
 *     long  version / int sourceLength / int fragmentCount / int fragmentSize
 *     utf   sourceSha256 / long issuedAt / utf signature
 *   分片段（拉取分片且 status=OK 时）:
 *     int   index / int length / bytes data / utf sha256
 * </pre>
 *
 * <p>清单与分片拆成两次请求（先清单、验签，再逐片拉），是为避免“整源一次带完”
 * 时客户端无从判断哪一片被改；代价是一次拉取多几个往返，但分片大小可控。</p>
 */
public final class SupportFrame {

    /** 协议格式版本，随帧头一起协商，不一致直接拒绝。 */
    public static final int FORMAT_VERSION = 1;

    /** 单字段文本上限，防止恶意帧声明超大长度诱发分配放大。 */
    static final int MAX_UTF_BYTES = 64 * 1024;

    /** 单分片字节上限，与底层 TCP 帧上限留有余量。 */
    static final int MAX_FRAGMENT_BYTES = 1024 * 1024;

    /** 操作码：拉取清单。 */
    public static final byte OP_MANIFEST = 1;
    /** 操作码：拉取单个分片。 */
    public static final byte OP_FRAGMENT = 2;

    /** 响应状态：成功且带清单。 */
    public static final byte STATUS_OK = 0;
    /** 响应状态：版本未变，客户端沿用当前对象。 */
    public static final byte STATUS_NOT_CHANGED = 1;
    /** 响应状态：服务端无此对象。 */
    public static final byte STATUS_NOT_FOUND = 2;
    /** 响应状态：认证未通过。 */
    public static final byte STATUS_UNAUTHORIZED = 3;
    /** 响应状态：服务端错误。 */
    public static final byte STATUS_ERROR = 4;

    private SupportFrame() {
    }

    /**
     * 拉取请求（清单或分片共用同一形状，靠 op 区分）。
     *
     * @param op             操作码
     * @param objectId       对象标识
     * @param knownVersion   清单请求时为客户端当前版本（短路判断）；分片请求时为目标清单版本
     * @param index          分片序号，拉清单时传 -1
     * @param auth           认证材料（可为 null 表示匿名，服务端据此拒绝）
     */
    public record PullRequest(byte op, String objectId, long knownVersion, int index, SupportAuth auth) {

        /**
         * 紧凑构造器：归一并校验。
         *
         * @throws IllegalArgumentException 字段非法时
         */
        public PullRequest {
            if (op != OP_MANIFEST && op != OP_FRAGMENT) {
                throw new IllegalArgumentException("未知操作码: " + op);
            }
            if (objectId == null || objectId.isBlank()) {
                throw new IllegalArgumentException("objectId 不能为空");
            }
            objectId = objectId.trim();
            if (knownVersion < 0) {
                throw new IllegalArgumentException("knownVersion 不能为负数: " + knownVersion);
            }
            if (op == OP_FRAGMENT && index < 0) {
                throw new IllegalArgumentException("拉取分片时 index 不能为负数: " + index);
            }
        }

        /**
         * 把请求编成帧字节。
         *
         * @return 帧字节
         */
        public byte[] encode() {
            try {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(buffer);
                out.writeByte(FORMAT_VERSION);
                out.writeByte(op);
                out.writeLong(knownVersion);
                writeUtf(out, objectId);
                out.writeInt(index);
                writeAuth(out, auth);
                out.flush();
                return buffer.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("请求帧编码失败", e);
            }
        }

        /**
         * 请求正文摘要（供鉴权签名绑定正文，防中间人替换 objectId/version）。
         * 与 {@link SupportFrame#digest(PullRequest)} 同源，客户端签名与服务端验签必须一致。
         *
         * @return 摘要十六进制
         */
        public String payloadDigest() {
            return digest(this);
        }

        /**
         * 从帧字节解出请求。
         *
         * @param frame 帧字节
         * @return 请求
         */
        public static PullRequest decode(byte[] frame) {
            Objects.requireNonNull(frame, "frame");
            try {
                Cursor cursor = new Cursor(frame);
                int format = cursor.u8();
                if (format != FORMAT_VERSION) {
                    throw new IllegalArgumentException("协议版本不一致: " + format + "，期望 " + FORMAT_VERSION);
                }
                byte op = (byte) cursor.u8();
                long knownVersion = cursor.i64();
                String objectId = cursor.utf();
                int index = cursor.i32();
                SupportAuth auth = readAuth(cursor);
                cursor.requireEnd();
                return new PullRequest(op, objectId, knownVersion, index, auth);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("请求帧解码失败: " + e.getMessage(), e);
            }
        }
    }

    /**
     * 拉取响应（清单响应、分片响应与错误响应共用同一形状）。
     *
     * @param status   状态码
     * @param message  诊断信息
     * @param manifest 清单（拉清单且 OK 时非空）
     * @param fragment 分片（拉分片且 OK 时非空）
     */
    public record PullResponse(byte status, String message, SupportManifest manifest, SupportFragment fragment) {

        /**
         * 紧凑构造器：message 归一为空串不允许，错误回包必须带原因。
         */
        public PullResponse {
            message = message == null ? "" : message.trim();
            if (status == STATUS_ERROR || status == STATUS_UNAUTHORIZED || status == STATUS_NOT_FOUND) {
                if (message.isBlank()) {
                    message = switch (status) {
                        case STATUS_NOT_FOUND -> "对象不存在";
                        case STATUS_UNAUTHORIZED -> "认证未通过";
                        default -> "服务端错误";
                    };
                }
            }
        }

        /**
         * 成功响应（带清单）。
         *
         * @param manifest 清单
         * @return 响应
         */
        public static PullResponse manifestOk(SupportManifest manifest) {
            return new PullResponse(STATUS_OK, "OK", Objects.requireNonNull(manifest, "manifest"), null);
        }

        /**
         * 成功响应（带分片）。
         *
         * @param fragment 分片
         * @return 响应
         */
        public static PullResponse fragmentOk(SupportFragment fragment) {
            return new PullResponse(STATUS_OK, "OK", null, Objects.requireNonNull(fragment, "fragment"));
        }

        /**
         * 版本未变响应。
         *
         * @return 响应
         */
        public static PullResponse notChanged() {
            return new PullResponse(STATUS_NOT_CHANGED, "NOT_CHANGED", null, null);
        }

        /**
         * 错误响应（带原因，永不空文案）。
         *
         * @param status  状态码
         * @param message 原因
         * @return 响应
         */
        public static PullResponse error(byte status, String message) {
            return new PullResponse(status, message, null, null);
        }

        /**
         * 把响应编成帧字节。
         *
         * @return 帧字节
         */
        public byte[] encode() {
            try {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(buffer);
                out.writeByte(FORMAT_VERSION);
                out.writeByte(status);
                writeUtf(out, message);
                if (manifest != null) {
                    out.writeLong(manifest.version());
                    out.writeInt(manifest.sourceLength());
                    out.writeInt(manifest.fragmentCount());
                    out.writeInt(manifest.fragmentSize());
                    writeUtf(out, manifest.sourceSha256());
                    out.writeLong(manifest.issuedAt());
                    writeUtf(out, manifest.signature());
                }
                if (fragment != null) {
                    out.writeInt(fragment.index());
                    byte[] data = fragment.bytes();
                    out.writeInt(data.length);
                    out.write(data);
                    writeUtf(out, fragment.sha256());
                }
                out.flush();
                return buffer.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("响应帧编码失败", e);
            }
        }

        /**
         * 从帧字节解出响应。清单与分片按操作分开解码（见 {@link #decodeManifest} /
         * {@link #decodeFragment}），避免同形字节靠剩余长度猜形状。
         *
         * @param frame       帧字节
         * @param expectOp    发起的操作码（决定按清单还是按分片解）
         * @param objectId    补齐用对象标识（响应帧不回带）
         * @param knownVersion 补齐用期望版本（拉分片时用清单版本）
         * @return 响应
         */
        public static PullResponse decode(byte[] frame, byte expectOp, String objectId, long knownVersion) {
            Objects.requireNonNull(frame, "frame");
            try {
                Cursor cursor = new Cursor(frame);
                int format = cursor.u8();
                if (format != FORMAT_VERSION) {
                    throw new IllegalArgumentException("协议版本不一致: " + format + "，期望 " + FORMAT_VERSION);
                }
                byte status = (byte) cursor.u8();
                if (status < STATUS_OK || status > STATUS_ERROR) {
                    throw new IllegalArgumentException("未知响应状态: " + status);
                }
                String message = cursor.utf();
                SupportManifest manifest = null;
                SupportFragment fragment = null;
                if (status == STATUS_OK) {
                    if (cursor.remaining() == 0) {
                        throw new IllegalArgumentException("OK 响应缺少清单或分片正文");
                    }
                    if (expectOp == OP_FRAGMENT) {
                        fragment = readFragment(cursor, objectId, knownVersion);
                    } else {
                        manifest = readManifest(cursor, objectId);
                    }
                }
                cursor.requireEnd();
                return new PullResponse(status, message, manifest, fragment);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("响应帧解码失败: " + e.getMessage(), e);
            }
        }

        /** 按清单解已编码的响应帧（拉清单时用）。 */
        public static PullResponse decodeManifest(byte[] frame, String objectId) {
            return decode(frame, OP_MANIFEST, objectId, 0);
        }

        /** 按分片解已编码的响应帧（拉分片时用）。 */
        public static PullResponse decodeFragment(byte[] frame, String objectId, long version) {
            return decode(frame, OP_FRAGMENT, objectId, version);
        }

        private static SupportManifest readManifest(Cursor cursor, String objectId) {
            long version = cursor.i64();
            int sourceLength = cursor.i32();
            int fragmentCount = cursor.i32();
            int fragmentSize = cursor.i32();
            String sha = cursor.utf();
            long issuedAt = cursor.i64();
            String signature = cursor.utf();
            return new SupportManifest(objectId, version, sourceLength, fragmentCount, fragmentSize, sha, issuedAt, signature);
        }

        private static SupportFragment readFragment(Cursor cursor, String objectId, long version) {
            int index = cursor.i32();
            int length = cursor.i32();
            if (length < 0 || length > MAX_FRAGMENT_BYTES) {
                throw new IllegalArgumentException("分片长度非法: " + length);
            }
            byte[] data = cursor.bytes(length);
            String sha = cursor.utf();
            return new SupportFragment(objectId, version, index, data, sha);
        }
    }

    private static void writeUtf(DataOutputStream out, String value) throws IOException {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static void writeAuth(DataOutputStream out, SupportAuth auth) throws IOException {
        if (auth == null) {
            out.writeByte(0);
            return;
        }
        out.writeByte(1);
        writeUtf(out, auth.appKey());
        out.writeLong(auth.timestamp());
        writeUtf(out, auth.nonce());
        writeUtf(out, auth.signature());
    }

    private static SupportAuth readAuth(Cursor cursor) {
        int present = cursor.u8();
        if (present == 0) {
            return null;
        }
        String appKey = cursor.utf();
        long timestamp = cursor.i64();
        String nonce = cursor.utf();
        String signature = cursor.utf();
        return new SupportAuth(appKey, timestamp, nonce, signature);
    }

    /** 大端游标读，供帧编解码共用。 */
    static final class Cursor {
        private final byte[] data;
        private int pos;

        Cursor(byte[] data) {
            this.data = data;
        }

        int pos() {
            return pos;
        }

        void seek(int newPos) {
            pos = newPos;
        }

        int remaining() {
            return data.length - pos;
        }

        int u8() {
            require(1);
            return data[pos++] & 0xFF;
        }

        long i64() {
            require(8);
            long value = 0;
            for (int i = 0; i < 8; i++) {
                value = (value << 8) | (data[pos++] & 0xFFL);
            }
            return value;
        }

        int i32() {
            require(4);
            int value = 0;
            for (int i = 0; i < 4; i++) {
                value = (value << 8) | (data[pos++] & 0xFF);
            }
            return value;
        }

        String utf() {
            int length = i32();
            if (length < 0 || length > MAX_UTF_BYTES || length > remaining()) {
                throw new IllegalArgumentException("字符串长度非法: " + length);
            }
            String value = new String(data, pos, length, StandardCharsets.UTF_8);
            pos += length;
            return value;
        }

        byte[] bytes(int length) {
            if (length < 0 || length > remaining()) {
                throw new IllegalArgumentException("字节段长度非法: " + length);
            }
            byte[] value = new byte[length];
            System.arraycopy(data, pos, value, 0, length);
            pos += length;
            return value;
        }

        private void require(int needed) {
            if (remaining() < needed) {
                throw new IllegalArgumentException("帧不完整，剩余 " + remaining() + " 字节，需要 " + needed);
            }
        }

        void requireEnd() {
            if (remaining() != 0) {
                throw new IllegalArgumentException("帧尾随字节未消费: " + remaining());
            }
        }
    }

    /**
     * 请求正文摘要工具（供鉴权绑定）。
     *
     * @param request 请求
     * @return 摘要
     */
    public static String digest(PullRequest request) {
        List<String> parts = new ArrayList<>(4);
        parts.add(String.valueOf(request.op()));
        parts.add(request.objectId());
        parts.add(String.valueOf(request.knownVersion()));
        parts.add(String.valueOf(request.index()));
        return SupportManifest.sha256Hex(String.join("|", parts));
    }
}
